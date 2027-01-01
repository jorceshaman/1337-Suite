package com.danielsapps.suite1337.ui.gallery

import android.content.res.Resources
import android.os.Environment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.SafBucketId
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.data.local.PlaylistEntity
import com.danielsapps.suite1337.ui.ai.components.AiExecutionTargetSelectorRow
import com.danielsapps.suite1337.ui.ai.components.CloudBatchPreFlightDialog
import com.danielsapps.suite1337.ui.ai.components.CloudQuotaBlockedDialog
import java.io.File
import java.util.Locale
import kotlin.math.abs

@Composable
internal fun FolderDetailDialogsAndSheets(
    state: FolderDetailUiState,
    viewModel: FolderDetailViewModel,
    settings: AppSettings,
    resources: Resources,
    isVirtualFavorites: Boolean,
    privacyUnlocked: Boolean,
    onRequestPrivacyUnlock: ((reason: String, onGranted: () -> Unit) -> Unit)?,
    menuState: GalleryQuickSettingsMenuState,
    onUpdateMenuState: (GalleryQuickSettingsMenuState) -> Unit,
    showCreateFolderDialog: Boolean,
    newFolderNameInput: String,
    onNewFolderNameInputChange: (String) -> Unit,
    onOpenCreateFolderDialog: () -> Unit,
    onDismissCreateFolderDialog: () -> Unit,
    showFolderTagSheet: Boolean,
    onOpenFolderTagSheet: () -> Unit,
    onDismissFolderTagSheet: () -> Unit,
    activeAlbumAction: AlbumTransferAction?,
    onDismissAlbumAction: () -> Unit,
    showDeleteConfirm: Boolean,
    onDismissDeleteConfirm: () -> Unit,
    showAiTargetChooser: Boolean,
    onDismissAiTargetChooser: () -> Unit,
    onOpenAutoTaggerModels: (() -> Unit)?,
    onOpenInExplorer: ((String) -> Unit)?,
    onOpenDocumentsSearch: (() -> Unit)?,
    onOpenQuotaSettings: (() -> Unit)?,
    onOpenGallerySettings: (() -> Unit)?,
    mountRegistry: MountRegistry?,
    contextSubfolder: com.danielsapps.suite1337.core.gallery.GalleryFolder? = null,
    onDismissContextSubfolder: () -> Unit = {},
    onOpenSubfolder: (bucketId: String, folderName: String) -> Unit = { _, _ -> }
) {
    if (menuState.isMoreSettingsSheetOpen) {
        val resolvedDirPath = remember(state.bucketId, state.currentFolder, state.items) {
            when {
                state.bucketId.startsWith(MediaStoreRepository.DISK_BUCKET_PREFIX) ->
                    state.bucketId.removePrefix(MediaStoreRepository.DISK_BUCKET_PREFIX)
                state.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) &&
                    SafBucketId.decode(state.bucketId) == null ->
                    state.bucketId.removePrefix(MediaStoreRepository.HIDDEN_BUCKET_PREFIX)
                state.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) -> null
                state.bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX) ->
                    state.currentFolder?.lanMeta?.albumRemotePath
                else -> {
                    state.items.firstOrNull {
                        it.uri.scheme == "file" && !it.uri.path.isNullOrBlank()
                    }?.uri?.path?.let { File(it).parent }
                        ?: state.currentFolder?.relativePath
                            ?.takeIf { it.isNotBlank() }
                            ?.let { File(Environment.getExternalStorageDirectory(), it.trim('/')).absolutePath }
                }
            }
        }
        val isLanFolder = state.bucketId.startsWith(com.danielsapps.suite1337.core.gallery.lan.LAN_BUCKET_PREFIX)
        GalleryOptionsSheet(
            isFolderDetail = true,
            sortOption = state.sortOption,
            onSelectSortOption = viewModel::setSortOption,
            thumbnailFitMode = state.thumbnailFitMode,
            onSetThumbnailFitMode = viewModel::setThumbnailFitMode,
            gridColumns = state.mediaGridColumns,
            minGridColumns = GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
            maxGridColumns = GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
            onChangeGridColumns = viewModel::setMediaGridColumns,
            folderDetailSubfolderLayout = state.folderDetailSubfolderLayout,
            onSetFolderDetailSubfolderLayout = viewModel::setFolderDetailSubfolderLayout,
            openedMediaBrightnessMode = settings.openedMediaBrightnessMode,
            onSetOpenedMediaBrightnessMode = viewModel::setOpenedMediaBrightnessMode,
            activeMediaFilter = state.mediaFilter,
            onSelectMediaFilter = viewModel::setMediaFilter,
            showHiddenFolders = settings.showHiddenFolders,
            onSetShowHiddenFolders = if (settings.isHiddenFoldersFeatureEnabled) {
                { targetShow ->
                    if (targetShow && settings.requirePrivacyAuth && !privacyUnlocked && onRequestPrivacyUnlock != null) {
                        onRequestPrivacyUnlock(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                            viewModel.setShowHiddenFolders(true)
                        }
                    } else {
                        viewModel.setShowHiddenFolders(targetShow)
                    }
                }
            } else null,
            onEnterSelectionMode = viewModel::enterSelectionMode,
            onCreateNewFolder = if (!isVirtualFavorites && !isLanFolder && !resolvedDirPath.isNullOrBlank()) {
                {
                    newFolderNameInput.let { onNewFolderNameInputChange("") }
                    onOpenCreateFolderDialog()
                }
            } else null,
            onFindDocumentsAndReceipts = onOpenDocumentsSearch,
            onRevealInFileExplorer = if (onOpenInExplorer != null &&
                settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                !resolvedDirPath.isNullOrBlank()
            ) {
                { onOpenInExplorer(resolvedDirPath) }
            } else null,
            onAutoTagLibrary = if (!isVirtualFavorites &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                (state.isAutoTaggerInstalled || settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER))
            ) {
                {
                    if (state.isAutoTaggerInstalled) viewModel.enqueueAutoTagFolder()
                    else onOpenAutoTaggerModels?.invoke()
                }
            } else null,
            onSetFolderTags = if (!isVirtualFavorites) onOpenFolderTagSheet else null,
            isFolderPinned = state.currentFolder?.isPinned == true,
            onTogglePinFolder = if (!isVirtualFavorites) viewModel::togglePinFolder else null,
            isFolderProtected = state.currentFolder?.isProtected == true,
            onToggleProtectFolder = if (!isVirtualFavorites) viewModel::toggleProtectFolder else null,
            hasCustomFolderCover = state.currentFolder?.hasCustomCover == true,
            onResetFolderCover = if (!isVirtualFavorites) viewModel::resetCustomCover else null,
            onOpenAllGallerySettings = onOpenGallerySettings,
            onDismiss = { onUpdateMenuState(menuState.onDismissMoreSettingsSheet()) }
        )
    }

    if (showCreateFolderDialog) {
        val parentDir = remember(state.bucketId, state.currentFolder, state.items) {
            when {
                state.bucketId.startsWith(MediaStoreRepository.DISK_BUCKET_PREFIX) ->
                    File(state.bucketId.removePrefix(MediaStoreRepository.DISK_BUCKET_PREFIX))
                state.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) &&
                    SafBucketId.decode(state.bucketId) == null ->
                    File(state.bucketId.removePrefix(MediaStoreRepository.HIDDEN_BUCKET_PREFIX))
                else -> state.currentFolder?.relativePath
                    ?.takeIf { it.isNotBlank() }
                    ?.let { File(Environment.getExternalStorageDirectory(), it.trim('/')) }
                    ?: Environment.getExternalStorageDirectory()
            }
        }
        AlertDialog(
            onDismissRequest = onDismissCreateFolderDialog,
            title = { Text(stringResource(R.string.gallery_create_folder_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.gallery_create_folder_location, parentDir.absolutePath),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newFolderNameInput,
                        onValueChange = onNewFolderNameInputChange,
                        label = { Text(stringResource(R.string.folder_picker_new_folder_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = newFolderNameInput.isNotBlank() &&
                        !newFolderNameInput.contains('/') &&
                        !newFolderNameInput.contains('\\'),
                    onClick = {
                        val name = newFolderNameInput.trim()
                        onDismissCreateFolderDialog()
                        val target = File(parentDir, name)
                        if (runCatching { target.exists() || target.mkdirs() }.getOrDefault(false)) {
                            onOpenInExplorer?.invoke(target.absolutePath)
                        }
                    }
                ) { Text(stringResource(R.string.folder_picker_create_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissCreateFolderDialog) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showFolderTagSheet && !isVirtualFavorites) {
        FolderTagSheet(
            title = stringResource(R.string.folder_tag_sheet_title),
            subtitle = stringResource(R.string.folder_subtitle_named, state.folderName),
            initialTags = state.currentFolder?.effectiveTags ?: emptySet(),
            isManualInitially = state.currentFolder?.isManualTag == true,
            onApplyTags = viewModel::setFolderMediaTags,
            onResetToAuto = { viewModel.setFolderMediaTags(emptySet()) },
            onDismiss = onDismissFolderTagSheet
        )
    }

    activeAlbumAction?.let { action ->
        UniversalStorageFolderPickerSheet(
            action = action,
            itemCount = state.selectedItems.size,
            mountRegistry = mountRegistry,
            initialShowHidden = settings.showHiddenFolders,
            onSelectDestination = { destination ->
                onDismissAlbumAction()
                when (action) {
                    AlbumTransferAction.COPY -> viewModel.copySelectedToDestination(destination)
                    AlbumTransferAction.MOVE -> viewModel.moveSelectedToDestination(destination)
                }
            },
            onDismiss = onDismissAlbumAction
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = onDismissDeleteConfirm,
            title = {
                Text(
                    pluralStringResource(
                        if (settings.isRecycleBinActive) R.plurals.gallery_delete_items_recycle_title
                        else R.plurals.gallery_delete_items_permanent_title,
                        state.selectedIds.size,
                        state.selectedIds.size
                    )
                )
            },
            text = {
                Text(
                    if (settings.isRecycleBinActive) {
                        stringResource(
                            R.string.folder_detail_delete_recycle_body,
                            state.folderName,
                            pluralStringResource(R.plurals.common_days_count, settings.recycleBinRetentionDays, settings.recycleBinRetentionDays)
                        )
                    } else {
                        stringResource(R.string.folder_detail_delete_permanent_body, state.folderName)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { onDismissDeleteConfirm(); viewModel.deleteSelected() }) {
                    Text(
                        stringResource(
                            if (settings.isRecycleBinActive) R.string.common_move_to_recycle_bin else R.string.gallery_delete_permanently
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteConfirm) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showAiTargetChooser) {
        var selected by remember(state.availableAiBatchTargets) {
            mutableStateOf(
                state.availableAiBatchTargets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM }
                    ?: state.availableAiBatchTargets.firstOrNull()
                    ?: AiExecutionTarget.ON_DEVICE
            )
        }
        AlertDialog(
            onDismissRequest = onDismissAiTargetChooser,
            title = { Text(stringResource(R.string.folder_detail_vision_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.folder_detail_vision_dialog_body, state.folderName),
                        style = MaterialTheme.typography.bodySmall
                    )
                    AiExecutionTargetSelectorRow(
                        availableTargets = state.availableAiBatchTargets,
                        selectedTarget = selected,
                        onSelectTarget = { selected = it }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { onDismissAiTargetChooser(); viewModel.requestAutoTagWithAiTarget(selected) }) {
                    Text(stringResource(R.string.folder_detail_vision_start))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissAiTargetChooser) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    state.pendingCloudBatchPreFlight?.let { preFlight ->
        CloudBatchPreFlightDialog(
            serviceId = preFlight.target.serviceId!!,
            plannedItemsCount = preFlight.plannedCount,
            skippedProtectedCount = preFlight.skippedProtectedCount,
            ledgerSummary = preFlight.ledgerSummary,
            onConfirm = viewModel::confirmCloudBatchPreFlight,
            onDismiss = viewModel::dismissCloudBatchPreFlight
        )
    }

    state.quotaBlockPrompt?.let { q ->
        CloudQuotaBlockedDialog(
            serviceId = q.serviceId,
            reason = q.reason,
            capMetric = q.capMetric,
            usedValue = q.usedValue,
            capValue = q.capValue,
            onUseLocalOrSelfHosted = {
                viewModel.dismissQuotaBlockPrompt()
                val selfHosted = state.availableAiBatchTargets.firstOrNull { it == AiExecutionTarget.SELF_HOSTED_LLM }
                    ?: AiExecutionTarget.ON_DEVICE
                viewModel.requestAutoTagWithAiTarget(selfHosted)
            },
            onOpenQuotaSettings = {
                viewModel.dismissQuotaBlockPrompt()
                onOpenQuotaSettings?.invoke()
            },
            onDismiss = viewModel::dismissQuotaBlockPrompt
        )
    }

    contextSubfolder?.let { sub ->
        val subPath = when {
            sub.bucketId.startsWith(MediaStoreRepository.DISK_BUCKET_PREFIX) ->
                sub.bucketId.removePrefix(MediaStoreRepository.DISK_BUCKET_PREFIX)
            sub.bucketId.startsWith(MediaStoreRepository.HIDDEN_BUCKET_PREFIX) &&
                SafBucketId.decode(sub.bucketId) == null ->
                sub.bucketId.removePrefix(MediaStoreRepository.HIDDEN_BUCKET_PREFIX)
            sub.lanMeta != null -> sub.lanMeta.albumRemotePath
            sub.relativePath.isNotBlank() ->
                File(Environment.getExternalStorageDirectory(), sub.relativePath.trim('/')).absolutePath
            else -> null
        }
        LocalSubfolderActionsSheet(
            folder = sub,
            onOpen = { onOpenSubfolder(sub.bucketId, sub.displayName) },
            onTogglePin = if (sub.lanMeta == null) {
                { viewModel.togglePinSubfolder(sub.bucketId) }
            } else null,
            onRevealInExplorer = if (onOpenInExplorer != null &&
                settings.isFeatureVisible(AppFeature.FILE_EXPLORER) &&
                !subPath.isNullOrBlank()
            ) {
                { onOpenInExplorer(subPath) }
            } else null,
            onDismiss = onDismissContextSubfolder
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AudiobookResumePanel(
    session: FolderAudioSessionState,
    onResumeOrToggle: () -> Unit,
    onSkipBack15: () -> Unit,
    onForward30: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onExpandNowPlaying: (() -> Unit)?
) {
    val activePos = session.positionMs.takeIf { it > 0L } ?: session.savedResumePositionMs
    val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Headphones, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = session.currentChapter?.let { stringResource(R.string.folder_detail_audiobook_header_chapter, it.title) }
                            ?: stringResource(R.string.folder_launch_audiobook),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = session.currentTrack?.displayName ?: session.savedResumeTrackTitle
                            ?: stringResource(R.string.folder_detail_audiobook_ready),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(
                            R.string.folder_detail_audio_progress_engine,
                            formatAudioDuration(activePos),
                            formatAudioDuration(session.durationMs),
                            stringResource(session.activeEngine.labelRes)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                    )
                }
                if (onExpandNowPlaying != null) {
                    IconButton(onClick = onExpandNowPlaying) {
                        Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.player_open_chapters_desc))
                    }
                }
            }
            session.smartRewindNotice?.let { notice ->
                Text(text = notice.asString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = onResumeOrToggle, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(if (session.isPlaying) R.string.player_action_pause else R.string.player_action_resume))
                }
                OutlinedButton(onClick = onSkipBack15, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.player_skip_back_15s))
                }
                OutlinedButton(onClick = onForward30, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Forward30, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.player_skip_forward_30s))
                }
                speeds.forEach { spd ->
                    FilterChip(
                        selected = abs(session.playbackSpeed - spd) < 0.05f,
                        onClick = { onSelectSpeed(spd) },
                        label = { Text(stringResource(R.string.player_speed_chip, spd)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MusicPlaylistPanel(
    session: FolderAudioSessionState,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onReshuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onExpandNowPlaying: (() -> Unit)?
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.folder_detail_playlist_header,
                            session.currentIndex + 1,
                            session.tracks.size,
                            stringResource(session.activeEngine.labelRes)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = session.currentTrack?.displayName ?: stringResource(R.string.folder_detail_playlist_tap_prompt),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = formatAudioDuration(session.positionMs), style = MaterialTheme.typography.labelSmall)
                    if (onExpandNowPlaying != null) {
                        IconButton(onClick = onExpandNowPlaying) {
                            Icon(Icons.Default.Tune, contentDescription = stringResource(R.string.player_open_effects_desc))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onPrevious) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = stringResource(R.string.player_action_previous))
                }
                FilledTonalButton(onClick = onPlayPause, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                    Text(stringResource(if (session.isPlaying) R.string.player_action_pause else R.string.player_action_play))
                }
                IconButton(onClick = onNext) {
                    Icon(Icons.Default.SkipNext, contentDescription = stringResource(R.string.player_action_next))
                }
                FilterChip(
                    selected = session.shuffleEnabled,
                    onClick = onToggleShuffle,
                    label = { Text(stringResource(R.string.player_shuffle_off)) },
                    leadingIcon = { Icon(Icons.Default.Shuffle, contentDescription = null) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                if (session.shuffleEnabled) {
                    FilterChip(
                        selected = false,
                        onClick = onReshuffle,
                        label = { Text(stringResource(R.string.player_reshuffle)) },
                        leadingIcon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                FilterChip(
                    selected = session.repeatMode != PlaylistEntity.REPEAT_OFF,
                    onClick = onCycleRepeat,
                    label = {
                        Text(
                            stringResource(
                                when (session.repeatMode) {
                                    PlaylistEntity.REPEAT_ONE -> R.string.player_repeat_one
                                    PlaylistEntity.REPEAT_ALL -> R.string.player_repeat_all
                                    else -> R.string.player_repeat_off
                                }
                            )
                        )
                    },
                    leadingIcon = {
                        Icon(
                            if (session.repeatMode == PlaylistEntity.REPEAT_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

private fun formatAudioDuration(ms: Long): String {
    if (ms <= 0L) return "0:00"
    val totalSec = ms / 1000L
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
