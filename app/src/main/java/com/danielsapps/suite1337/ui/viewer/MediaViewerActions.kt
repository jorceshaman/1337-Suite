package com.danielsapps.suite1337.ui.viewer

import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.BatchRenamePreviewRow
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.TiffPageHelper
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaInspector
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MotionPhotoExtractor
import com.danielsapps.suite1337.core.media.MotionPhotoProbe
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.media.photo.QrScanResult
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.player.PlayerTrackOption
import com.danielsapps.suite1337.core.player.VideoScaleMode
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinMedia3StreamFactory
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.flow.first
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.MediaMetadataCacheDao
import com.danielsapps.suite1337.data.local.MediaMetadataCacheEntity
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.MediaTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import coil3.memory.MemoryCache
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.viewer.EphemeralViewerPhotoLoader
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge

internal fun MediaViewerViewModel.updateExifDateTimeExt(item: GalleryMediaItem, newTimestampMs: Long) {
        viewModelScope.launch {
            isTransferringFlow.value = true
            val fixer = batchRenameDateFixer ?: BatchRenameDateFixer(
                appContext,
                scopedStorage ?: ScopedMediaStorage(appContext)
            )
            val result = fixer.applyDateFixes(
                rows = listOf(
                    BatchRenamePreviewRow(
                        item = item,
                        newDisplayName = item.displayName,
                        parsedTimestampMs = newTimestampMs
                    )
                ),
                writeExifDateForJpeg = true
            )
            isTransferringFlow.value = false
            if (result.succeededCount > 0) {
                metadataCacheDao?.let { dao ->
                    runCatching {
                        val existing = dao.getByUri(item.uri.toString())
                        dao.upsert(
                            (existing ?: MediaMetadataCacheEntity(uri = item.uri.toString()))
                                .copy(dateTakenMs = newTimestampMs, updatedAtMs = System.currentTimeMillis())
                        )
                    }
                }
                repository.refresh()
                inspectItem(item)
                statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_exif_updated)
            } else {
                statusMessageFlow.value = UiText.StringResource(
                    R.string.viewer_status_date_update_failed,
                    result.failures.firstOrNull()?.second
                        ?: UiText.StringResource(R.string.viewer_status_unsupported_file)
                )
            }
        }
    }

internal fun MediaViewerViewModel.toggleFavoriteExt(item: GalleryMediaItem) {
        val prefs = settingsPreferences ?: return
        viewModelScope.launch {
            val isNowFav = item.uri.toString() !in prefs.settingsState.value.favoriteUris
            prefs.toggleFavoriteUri(item.uri.toString())
            statusMessageFlow.value = UiText.StringResource(
                if (isNowFav) R.string.viewer_status_added_fav else R.string.viewer_status_removed_fav
            )
        }
    }

internal fun MediaViewerViewModel.setAsFolderCoverExt(item: GalleryMediaItem) {
        val prefs = settingsPreferences ?: return
        viewModelScope.launch {
            prefs.setCustomFolderCover(item.bucketId, item.uri.toString())
            statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_set_cover, item.bucketName)
        }
    }

internal fun MediaViewerViewModel.saveTransformedPhotoCopyExt(item: GalleryMediaItem, rotationDegrees: Int, mirrorHorizontal: Boolean) {
        val normRot = ((rotationDegrees % 360) + 360) % 360
        if (normRot == 0 && !mirrorHorizontal) return
        viewModelScope.launch {
            isTransferringFlow.value = true
            val storage = scopedStorage ?: ScopedMediaStorage(appContext)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val transcoder = imageFormatTranscoder
                    val baseName = "${item.displayName.substringBeforeLast('.')}_transformed"
                    if (transcoder != null) {
                        val decoded = transcoder.decodeBitmap(item.uri)
                        var rotated: Bitmap? = null
                        var finalBmp: Bitmap? = null
                        val scratch = storage.createScratchFile(
                            prefix = "viewer_transform_",
                            extension = if (item.extension.equals("png", ignoreCase = true)) "png" else "jpg"
                        )
                        try {
                            val afterRotate = if (normRot != 0) {
                                ImageFormatTranscoder.rotateBitmapPreservingGainmap(decoded, normRot)
                            } else {
                                decoded
                            }
                            rotated = afterRotate
                            val afterFlip = if (mirrorHorizontal) {
                                ImageFormatTranscoder.flipBitmapPreservingGainmap(
                                    afterRotate,
                                    flipHorizontal = true,
                                    flipVertical = false
                                )
                            } else {
                                afterRotate
                            }
                            finalBmp = afterFlip
                            val outFormat = if (item.extension.equals("png", ignoreCase = true)) {
                                ImageOutputFormat.PNG
                            } else {
                                ImageOutputFormat.JPEG
                            }
                            transcoder.encodeBitmapToFile(
                                bitmap = afterFlip,
                                format = outFormat,
                                quality = 95,
                                outFile = scratch
                            )
                            storage.commitScratchFile(
                                scratchFile = scratch,
                                explicitTargetUri = null,
                                suggestedBaseName = baseName,
                                extension = outFormat.extension,
                                mimeType = outFormat.mimeType,
                                resolutionLabel = "${afterFlip.width}x${afterFlip.height}",
                                codecLabel = outFormat.label,
                                toolLabel = "transform"
                            )
                        } finally {
                            scratch.delete()
                            if (finalBmp != null && finalBmp !== rotated && finalBmp !== decoded) {
                                finalBmp.recycle()
                            }
                            if (rotated != null && rotated !== decoded) {
                                rotated.recycle()
                            }
                            decoded.recycle()
                        }
                    } else {
                        val decoded = storage.openInputStream(item.uri)?.use { stream ->
                            BitmapFactory.decodeStream(stream)
                        } ?: error(appContext.getString(R.string.viewer_status_decode_transform_failed))
                        var transformed: Bitmap? = null
                        try {
                            val matrix = Matrix().apply {
                                if (normRot != 0) postRotate(normRot.toFloat())
                                if (mirrorHorizontal) postScale(-1f, 1f)
                            }
                            transformed = Bitmap.createBitmap(
                                decoded,
                                0,
                                0,
                                decoded.width,
                                decoded.height,
                                matrix,
                                true
                            )
                            val format = if (item.extension.equals("png", ignoreCase = true)) {
                                Bitmap.CompressFormat.PNG
                            } else {
                                Bitmap.CompressFormat.JPEG
                            }
                            storage.saveBitmapToMediaStore(
                                bitmap = transformed,
                                explicitTargetUri = null,
                                suggestedBaseName = baseName,
                                format = format,
                                quality = 95
                            )
                        } finally {
                            if (transformed != null && transformed !== decoded) {
                                transformed.recycle()
                            }
                            decoded.recycle()
                        }
                    }
                }
            }
            isTransferringFlow.value = false
            result.onSuccess {
                repository.refresh()
                statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_saved_transform)
            }.onFailure { err ->
                statusMessageFlow.value = UiText.StringResource(
                    R.string.viewer_status_transform_failed,
                    err.message?.takeIf { it.isNotBlank() } ?: UiText.StringResource(R.string.common_unknown)
                )
            }
        }
    }

internal fun MediaViewerViewModel.scanQrBarcodeExt(item: GalleryMediaItem) {
        if (item.isVideo || item.isAudio) return
        qrScanJob?.cancel()
        qrScanJob = viewModelScope.launch {
            qrScanStateFlow.value = true to null
            val storage = scopedStorage ?: ScopedMediaStorage(appContext)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bitmap = imageFormatTranscoder?.decodeBitmap(item.uri, maxDimensionPx = 2048)
                        ?: storage.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it) }
                        ?: error(appContext.getString(R.string.viewer_status_decode_qr_failed))
                    try {
                        ColorPaletteAndQrEngine.scanQrOrBarcode(bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
            result.onSuccess { scan ->
                if (scan != null) {
                    qrScanStateFlow.value = false to scan
                } else {
                    qrScanStateFlow.value = false to null
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_no_qr_found)
                }
            }.onFailure { err ->
                qrScanStateFlow.value = false to null
                statusMessageFlow.value = UiText.StringResource(
                    R.string.viewer_status_qr_failed,
                    err.message?.takeIf { it.isNotBlank() } ?: UiText.StringResource(R.string.common_unknown)
                )
            }
        }
    }

internal fun MediaViewerViewModel.clearQrScanResultExt() {
        qrScanStateFlow.value = false to null
    }

internal fun MediaViewerViewModel.resolveGrantableUriExt(item: GalleryMediaItem): Uri {
        val transfer = fileTransferManager ?: FileTransferManager(appContext, fileOperations)
        return transfer.resolveGrantableUri(item.uri, item.displayName)
    }

internal fun MediaViewerViewModel.extractMotionPhotoVideoExt(item: GalleryMediaItem) {
        val extractor = motionPhotoExtractor ?: return
        viewModelScope.launch {
            isTransferringFlow.value = true
            runCatching { extractor.extractEmbeddedVideo(item.uri) }
                .onSuccess {
                    repository.refresh()
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_motion_video_saved)
                }
                .onFailure { err ->
                    statusMessageFlow.value = UiText.StringResource(
                        R.string.viewer_status_motion_extract_failed,
                        err.message?.takeIf { it.isNotBlank() } ?: UiText.StringResource(R.string.common_unknown)
                    )
                }
            isTransferringFlow.value = false
        }
    }

internal fun MediaViewerViewModel.saveCleanMotionPhotoStillExt(item: GalleryMediaItem) {
        val extractor = motionPhotoExtractor ?: return
        viewModelScope.launch {
            isTransferringFlow.value = true
            runCatching { extractor.saveCleanStillPhoto(item.uri) }
                .onSuccess {
                    repository.refresh()
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_motion_still_saved)
                }
                .onFailure { err ->
                    statusMessageFlow.value = UiText.StringResource(
                        R.string.viewer_status_motion_still_failed,
                        err.message?.takeIf { it.isNotBlank() } ?: UiText.StringResource(R.string.common_unknown)
                    )
                }
            isTransferringFlow.value = false
        }
    }

internal fun MediaViewerViewModel.selectTiffPageExt(pageIndex: Int) {
        val current = tiffStateFlow.value
        val uri = current.uri ?: return
        val clamped = pageIndex.coerceIn(0, (current.pageCount - 1).coerceAtLeast(0))
        if (clamped == current.currentPage && current.decodedBitmap != null) return

        tiffJob?.cancel()
        tiffJob = viewModelScope.launch {
            tiffStateFlow.value = current.copy(currentPage = clamped, isLoadingPage = true)
            val bmp = TiffPageHelper.decodePage(appContext, uri, clamped)
            tiffStateFlow.value = current.copy(
                currentPage = clamped,
                decodedBitmap = bmp,
                isLoadingPage = false
            )
        }
    }

internal fun MediaViewerViewModel.togglePlayPauseExt() = hybridPlayer.togglePlayPause()

internal fun MediaViewerViewModel.pauseVideoExt() {
        hybridPlayer.pause()
        persistActiveVideoProgress(markPausedNow = true)
    }

internal fun MediaViewerViewModel.releaseVideoForBackgroundAudioHandoffExt(): Long {
        val posMs = hybridPlayer.currentPositionMs().coerceAtLeast(0L)
        persistActiveVideoProgress(markPausedNow = true)
        activeVideoUri = null
        activeVideoItem = null
        hybridPlayer.releaseVideoDecoderAndStop()
        return posMs
    }

internal fun MediaViewerViewModel.seekToExt(ms: Long) {
        hybridPlayer.seekTo(ms)
        persistActiveVideoProgress(markPausedNow = !playerState.value.isPlaying)
    }

internal fun MediaViewerViewModel.seekDeltaMsExt(deltaMs: Long) {
        val cur = hybridPlayer.currentPositionMs()
        val dur = playerState.value.durationMs
        val target = if (dur > 0L) (cur + deltaMs).coerceIn(0L, dur) else (cur + deltaMs).coerceAtLeast(0L)
        hybridPlayer.seekTo(target)
        persistActiveVideoProgress(markPausedNow = !playerState.value.isPlaying)
    }

internal fun MediaViewerViewModel.setEnginePreferenceExt(pref: PlayerEnginePreference) = hybridPlayer.setEnginePreference(pref)

internal fun MediaViewerViewModel.setPlaybackSpeedExt(speed: Float) = hybridPlayer.setPlaybackSpeed(speed)

internal fun MediaViewerViewModel.selectAudioTrackExt(option: PlayerTrackOption) = hybridPlayer.selectAudioTrack(option)

internal fun MediaViewerViewModel.selectSubtitleTrackExt(option: PlayerTrackOption?) = hybridPlayer.selectSubtitleTrack(option)

internal fun MediaViewerViewModel.toggleVideoScaleModeExt() {
        val next = videoScaleModeFlow.value.nextMode()
        videoScaleModeFlow.value = next
        hybridPlayer.setVideoScaleMode(next)
    }

internal fun MediaViewerViewModel.cycleVideoScaleModeExt(): VideoScaleMode {
        val next = videoScaleModeFlow.value.nextMode()
        videoScaleModeFlow.value = next
        hybridPlayer.setVideoScaleMode(next)
        return next
    }

internal fun MediaViewerViewModel.setAudioDelayMsExt(delayMs: Long) = hybridPlayer.setAudioDelayMs(delayMs)
internal fun MediaViewerViewModel.stepAudioDelayMsExt(deltaMs: Long) =
    hybridPlayer.setAudioDelayMs(playerState.value.audioDelayMs + deltaMs)
internal fun MediaViewerViewModel.setSubtitleDelayMsExt(delayMs: Long) = hybridPlayer.setSubtitleDelayMs(delayMs)
internal fun MediaViewerViewModel.stepSubtitleDelayMsExt(deltaMs: Long) =
    hybridPlayer.setSubtitleDelayMs(playerState.value.subtitleDelayMs + deltaMs)
internal fun MediaViewerViewModel.setLiveLevelerConfigExt(
    config: com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig,
    hardwareDpActive: Boolean
) = hybridPlayer.setLiveLevelerConfig(config, hardwareDpActive = hardwareDpActive)
internal fun MediaViewerViewModel.setVlcOverAmplifiedVolumeExt(percent: Int) =
    hybridPlayer.setVlcOverAmplifiedVolume(percent)
internal fun MediaViewerViewModel.setVideoHorizontalDragSeekEnabledExt(enabled: Boolean) {
    settingsPreferences?.let { prefs -> viewModelScope.launch { prefs.setVideoHorizontalDragSeekEnabled(enabled) } }
}
internal fun MediaViewerViewModel.setRememberedViewerBrightnessPercentExt(percent: Int) {
    settingsPreferences?.let { prefs -> viewModelScope.launch { prefs.setRememberedViewerBrightnessPercent(percent) } }
}

internal fun MediaViewerViewModel.setAbLoopStartExt() {
        val pos = hybridPlayer.currentPositionMs()
        val cur = abLoopFlow.value
        val validEnd = cur.endMs?.takeIf { it > pos + 200L }
        abLoopFlow.value = AbLoopState(
            startMs = pos,
            endMs = validEnd,
            isEnabled = validEnd != null
        )
        statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_ab_start_set)
    }

internal fun MediaViewerViewModel.setAbLoopEndExt() {
        val pos = hybridPlayer.currentPositionMs()
        val cur = abLoopFlow.value
        val start = cur.startMs ?: 0L
        if (pos <= start + 200L) {
            statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_ab_need_later_b)
            return
        }
        abLoopFlow.value = AbLoopState(
            startMs = start,
            endMs = pos,
            isEnabled = true
        )
        hybridPlayer.seekTo(start)
        statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_ab_active)
    }

internal fun MediaViewerViewModel.toggleAbLoopExt() {
        val cur = abLoopFlow.value
        if (cur.isEnabled) {
            abLoopFlow.value = cur.copy(isEnabled = false)
        } else if (cur.isReady) {
            abLoopFlow.value = cur.copy(isEnabled = true)
            cur.startMs?.let { hybridPlayer.seekTo(it) }
        } else {
            // Quick 1-tap A-B loop sets A at current position
            setAbLoopStart()
        }
    }

internal fun MediaViewerViewModel.clearAbLoopExt() {
        abLoopFlow.value = AbLoopState()
    }

internal fun MediaViewerViewModel.copyItemToDestinationExt(item: GalleryMediaItem, destination: com.danielsapps.suite1337.core.gallery.TransferDestination) {
        val manager = fileTransferManager
        if (manager == null) {
            copyItemToAlbum(item, destination.displayLabel)
            return
        }
        viewModelScope.launch {
            isTransferringFlow.value = true
            val result = manager.copyItemsToDestination(listOf(item), destination)
            isTransferringFlow.value = false
            repository.refresh()
            statusMessageFlow.value = if (result.succeededItems.isNotEmpty()) {
                UiText.StringResource(R.string.viewer_status_copied_to, item.displayName, destination.displayLabel)
            } else {
                UiText.StringResource(
                    R.string.viewer_status_copy_failed,
                    result.failures.firstOrNull()?.second ?: UiText.StringResource(R.string.common_unknown)
                )
            }
        }
    }

internal fun MediaViewerViewModel.moveItemToDestinationExt(item: GalleryMediaItem, destination: com.danielsapps.suite1337.core.gallery.TransferDestination) {
        val manager = fileTransferManager
        if (manager == null) {
            moveItemToAlbum(item, destination.displayLabel)
            return
        }
        viewModelScope.launch {
            isTransferringFlow.value = true
            val result = manager.moveItemsToDestination(listOf(item), destination)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingSystemDeleteItem = item
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_confirm_move, destination.displayLabel)
            } else if (result.copiedCount > 0) {
                if (isExplorerSession) ExplorerMediaGalleryBridge.recordEntryRemoved(bucketId, item.displayName)
                com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.removeItem(bucketId, item.id, item.uri.toString())
                com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator.Default
                    .recordItemRemovedInViewer(viewerReturnScopeKey, item.id)
                statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_moved_to, item.displayName, destination.displayLabel)
            } else {
                statusMessageFlow.value = UiText.StringResource(
                    R.string.viewer_status_move_failed,
                    result.failures.firstOrNull()?.second ?: UiText.StringResource(R.string.common_unknown)
                )
            }
        }
    }

internal fun MediaViewerViewModel.stopPlaybackForViewerExitExt() {
        persistActiveVideoProgress(markPausedNow = true)
        hybridPlayer.pause()
        if (isExplorerSession) releaseEphemeralSessionOnClose()
    }

internal fun MediaViewerViewModel.copyItemToAlbumExt(item: GalleryMediaItem, albumName: String) {
        viewModelScope.launch {
            isTransferringFlow.value = true
            val result = fileTransferManager?.copyItemsToAlbum(listOf(item), albumName)
                ?: fileOperations.copyItemsToAlbum(listOf(item), albumName)
            isTransferringFlow.value = false
            repository.refresh()
            statusMessageFlow.value = if (result.succeededItems.isNotEmpty()) {
                UiText.StringResource(R.string.viewer_status_copied_to, item.displayName, albumName)
            } else {
                UiText.StringResource(
                    R.string.viewer_status_copy_failed,
                    result.failures.firstOrNull()?.second ?: UiText.StringResource(R.string.common_unknown)
                )
            }
        }
    }

internal fun MediaViewerViewModel.moveItemToAlbumExt(item: GalleryMediaItem, albumName: String) {
        viewModelScope.launch {
            isTransferringFlow.value = true
            val result = fileTransferManager?.moveItemsToAlbum(listOf(item), albumName)
                ?: fileOperations.moveItemsToAlbum(listOf(item), albumName)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingSystemDeleteItem = item
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_confirm_move, albumName)
            } else if (result.copiedCount > 0) {
                if (isExplorerSession) ExplorerMediaGalleryBridge.recordEntryRemoved(bucketId, item.displayName)
                com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.removeItem(bucketId, item.id, item.uri.toString())
                com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator.Default
                    .recordItemRemovedInViewer(viewerReturnScopeKey, item.id)
                statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_moved_to, item.displayName, albumName)
            } else {
                statusMessageFlow.value = UiText.StringResource(
                    R.string.viewer_status_move_failed,
                    result.failures.firstOrNull()?.second ?: UiText.StringResource(R.string.common_unknown)
                )
            }
        }
    }

internal fun MediaViewerViewModel.deleteItemExt(item: GalleryMediaItem) {
        viewModelScope.launch {
            isTransferringFlow.value = true
            val settings = settingsPreferences?.settingsState?.value
            if (recycleBinManager != null && settings != null && settings.isRecycleBinActive) {
                val result = recycleBinManager.moveToTrash(listOf(item), settings.recycleBinRetentionDays)
                isTransferringFlow.value = false
                repository.refresh()
                if (result.pendingDeleteIntentSender != null) {
                    pendingTrashRollbackIds = result.pendingRollbackEntryIds
                    pendingSystemDeleteItem = item
                    pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_backed_up_bin)
                } else if (result.backedUpCount > 0) {
                    pendingTrashRollbackIds = emptyList()
                    if (isExplorerSession) ExplorerMediaGalleryBridge.recordEntryRemoved(bucketId, item.displayName)
                    com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.removeItem(bucketId, item.id, item.uri.toString())
                    com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator.Default
                        .recordItemRemovedInViewer(viewerReturnScopeKey, item.id)
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_moved_to_bin, item.displayName)
                } else {
                    pendingTrashRollbackIds = emptyList()
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_trash_failed, item.displayName)
                }
            } else {
                pendingTrashRollbackIds = emptyList()
                val result = fileTransferManager?.deleteItems(listOf(item))
                    ?: fileOperations.deleteItems(listOf(item))
                isTransferringFlow.value = false
                repository.refresh()
                if (result.pendingDeleteIntentSender != null) {
                    pendingSystemDeleteItem = item
                    pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                } else if (result.deletedDirectlyCount > 0) {
                    if (isExplorerSession) ExplorerMediaGalleryBridge.recordEntryRemoved(bucketId, item.displayName)
                    com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.removeItem(bucketId, item.id, item.uri.toString())
                    com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator.Default
                        .recordItemRemovedInViewer(viewerReturnScopeKey, item.id)
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_deleted, item.displayName)
                } else {
                    statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_delete_failed, item.displayName)
                }
            }
        }
    }

internal fun MediaViewerViewModel.onSystemDeleteCompletedExt(confirmed: Boolean) {
        val rollbackIds = pendingTrashRollbackIds
        val removedItem = pendingSystemDeleteItem
        pendingTrashRollbackIds = emptyList()
        pendingSystemDeleteItem = null
        pendingDeleteSenderFlow.value = null
        viewModelScope.launch {
            fileTransferManager?.completePendingMoveMigrations(confirmed)
            if (confirmed && removedItem != null) {
                if (isExplorerSession) ExplorerMediaGalleryBridge.recordEntryRemoved(bucketId, removedItem.displayName)
                com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.removeItem(
                    bucketId,
                    removedItem.id,
                    removedItem.uri.toString()
                )
                com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator.Default
                    .recordItemRemovedInViewer(viewerReturnScopeKey, removedItem.id)
            }
            if (!confirmed && rollbackIds.isNotEmpty() && recycleBinManager != null) {
                recycleBinManager.rollbackPendingTrash(rollbackIds)
            }
            repository.refresh()
        }
        statusMessageFlow.value = UiText.StringResource(
            if (confirmed) R.string.viewer_status_item_removed else R.string.folder_status_deletion_cancelled
        )
    }

internal fun MediaViewerViewModel.clearStatusMessageExt() {
        statusMessageFlow.value = null
    }

internal fun launchViewerWallpaperPicker(
    context: Context,
    resources: android.content.res.Resources,
    viewModel: MediaViewerViewModel,
    item: GalleryMediaItem,
    onError: (String) -> Unit
) {
    val grantUri = runCatching { viewModel.resolveGrantableUri(item) }.getOrElse { item.uri }
    val launched = runCatching {
        context.startActivity(android.app.WallpaperManager.getInstance(context).getCropAndSetWallpaperIntent(grantUri).apply {
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }.isSuccess
    if (!launched) {
        val fallbackOk = runCatching {
            val attach = android.content.Intent(android.content.Intent.ACTION_ATTACH_DATA).apply {
                addCategory(android.content.Intent.CATEGORY_DEFAULT)
                setDataAndType(grantUri, "image/*")
                putExtra("mimeType", "image/*")
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(android.content.Intent.createChooser(attach, resources.getString(R.string.viewer_chooser_wallpaper)))
        }.isSuccess
        if (!fallbackOk) onError(resources.getString(R.string.viewer_no_wallpaper_picker))
    }
}

internal fun launchViewerExternalEditor(
    context: Context,
    resources: android.content.res.Resources,
    viewModel: MediaViewerViewModel,
    item: GalleryMediaItem,
    onError: (String) -> Unit
) {
    viewModel.pauseVideo()
    val grantUri = runCatching { viewModel.resolveGrantableUri(item) }.getOrElse { item.uri }
    val mime = if (item.isVideo) "video/*" else "image/*"
    val ok = runCatching {
        val editIntent = android.content.Intent(android.content.Intent.ACTION_EDIT).apply {
            setDataAndType(grantUri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(editIntent, resources.getString(R.string.viewer_chooser_external_edit)))
    }.isSuccess
    if (!ok) onError(resources.getString(R.string.viewer_no_external_editor))
}

internal suspend fun MediaViewerViewModel.refreshActiveGallerySessionAfterMutationExt() {
    val token = boundGallerySessionToken ?: return
    val session = com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.getSession(bucketId) ?: return
    if (session.isCustomCollection || session.sessionToken != token) return
    val sortOption = settingsPreferences?.settingsState?.value?.sortOption ?: session.sortOption
    val raw = runCatching {
        if (bucketId == MediaViewerViewModel.ALL_MEDIA_SCOPE) {
            repository.observeAllMedia(
                filter = session.mediaFilter,
                searchQuery = session.searchQuery,
                sortOption = sortOption
            ).first()
        } else {
            repository.observeMediaInFolder(
                bucketId = bucketId,
                filter = session.mediaFilter,
                searchQuery = session.searchQuery,
                sortOption = sortOption
            ).first()
        }
    }.getOrNull() ?: return
    val sorted = com.danielsapps.suite1337.core.gallery.GallerySortComparators.sortMediaItems(raw, sortOption)
    com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.updateSessionItems(bucketId, token, sorted, sortOption)
}

internal fun MediaViewerViewModel.buildStandaloneItemExt(uri: Uri, mimeHint: String?): GalleryMediaItem {
    val localFile = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) java.io.File(uri.path!!) else null
    var displayName: String? = localFile?.name
    var sizeBytes = localFile?.length() ?: 0L
    runCatching {
        appContext.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && displayName.isNullOrBlank()) displayName = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx) && sizeBytes <= 0L) sizeBytes = cursor.getLong(sizeIdx)
            }
        }
    }
    val cleanName = displayName?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null }
        ?: "shared_media"
    val resolvedMime = mimeHint?.takeIf { it.isNotBlank() && it != "*/*" }
        ?: runCatching { appContext.contentResolver.getType(uri) }.getOrNull().orEmpty()
    val ext = cleanName.substringAfterLast('.', "").lowercase()
        .ifBlank { MediaFormatRegistry.fromMimeType(resolvedMime)?.extension.orEmpty() }
    val spec = MediaFormatRegistry.resolve(fileName = cleanName, extension = ext.ifBlank { null }, mimeType = resolvedMime.ifBlank { null })
    val family = spec?.family ?: when {
        resolvedMime.startsWith("video/") -> com.danielsapps.suite1337.core.media.MediaFamily.VIDEO
        resolvedMime.contains("midi") -> com.danielsapps.suite1337.core.media.MediaFamily.MIDI
        resolvedMime.startsWith("audio/") -> com.danielsapps.suite1337.core.media.MediaFamily.AUDIO
        else -> com.danielsapps.suite1337.core.media.MediaFamily.IMAGE
    }
    val isVideo = family == com.danielsapps.suite1337.core.media.MediaFamily.VIDEO || resolvedMime.startsWith("video/")
    val parentRel = localFile?.parent?.removePrefix("/storage/emulated/0")?.trim('/') ?: ""
    return GalleryMediaItem(
        id = MediaViewerViewModel.STANDALONE_URI_SCOPE,
        mediaStoreId = null,
        uri = uri,
        displayName = cleanName,
        mimeType = resolvedMime.ifBlank { spec?.canonicalMime ?: "application/octet-stream" },
        extension = ext,
        sizeBytes = sizeBytes,
        width = 0,
        height = 0,
        durationMs = 0L,
        dateModifiedSec = (localFile?.lastModified() ?: System.currentTimeMillis()) / 1000L,
        dateTakenMs = localFile?.lastModified() ?: System.currentTimeMillis(),
        bucketId = MediaViewerViewModel.STANDALONE_URI_SCOPE,
        bucketName = appContext.getString(R.string.viewer_opened_media_bucket),
        relativePath = parentRel,
        isVideo = isVideo,
        mediaFamily = family
    )
}

