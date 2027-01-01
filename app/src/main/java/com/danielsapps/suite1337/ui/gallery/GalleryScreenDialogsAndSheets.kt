package com.danielsapps.suite1337.ui.gallery

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.explorer.IncludeNetworkFolderDraft
import com.danielsapps.suite1337.ui.explorer.IncludeNetworkFolderInGallerySheet
import com.danielsapps.suite1337.ui.explorer.IncludeNetworkFolderSubmission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun GalleryScreenDialogsAndSheets(
    state: GalleryUiState,
    viewModel: GalleryViewModel,
    settings: AppSettings,
    resources: Resources,
    privacyUnlocked: Boolean,
    menuState: GalleryQuickSettingsMenuState,
    onUpdateMenuState: (GalleryQuickSettingsMenuState) -> Unit,
    showGroupNameDialog: Boolean,
    groupNameInput: String,
    onGroupNameInputChange: (String) -> Unit,
    onDismissGroupNameDialog: () -> Unit,
    showCreateFolderDialog: Boolean,
    newFolderNameInput: String,
    onNewFolderNameInputChange: (String) -> Unit,
    onOpenCreateFolderDialog: () -> Unit,
    onDismissCreateFolderDialog: () -> Unit,
    showManageFoldersSheet: Boolean,
    onOpenManageFolders: () -> Unit,
    onDismissManageFolders: () -> Unit,
    showFolderTagSheet: Boolean,
    onDismissFolderTagSheet: () -> Unit,
    showFolderRulesSheet: Boolean,
    folderRulesTargets: List<GalleryFolder>,
    onOpenFolderRules: (List<GalleryFolder>) -> Unit,
    onDismissFolderRules: () -> Unit,
    activeAlbumAction: AlbumTransferAction?,
    onDismissAlbumAction: () -> Unit,
    showDeleteConfirm: Boolean,
    onDismissDeleteConfirm: () -> Unit,
    showDeleteFoldersConfirm: Boolean,
    onDismissDeleteFoldersConfirm: () -> Unit,
    lanContextFolder: GalleryFolder?,
    onUpdateLanContextFolder: (GalleryFolder?) -> Unit,
    lanEditDraft: IncludeNetworkFolderDraft?,
    onUpdateLanEditDraft: (IncludeNetworkFolderDraft?) -> Unit,
    uiScope: CoroutineScope,
    mountRegistry: MountRegistry?,
    guardPrivacyAction: (reason: String, action: () -> Unit) -> Unit,
    onOpenFolder: (bucketId: String, folderName: String) -> Unit,
    onOpenSearch: (() -> Unit)?,
    onOpenDocumentsSearch: (() -> Unit)?,
    onOpenInExplorer: ((String?) -> Unit)?,
    onOpenPlaces: (() -> Unit)?,
    onOpenRecycleBin: (() -> Unit)?,
    onOpenHealthScanner: (() -> Unit)?,
    onOpenAutoTagLibrary: ((targetBucketIds: List<String>, label: String) -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    onOpenGallerySettings: (() -> Unit)?,
    onOpenLicenses: () -> Unit,
    onRevealLanFolderInExplorer: ((mountId: String, remotePath: String) -> Unit)?,
    onUpdateLanFolderInclusion: (suspend (IncludeNetworkFolderDraft, IncludeNetworkFolderSubmission) -> Unit)?,
    onLoadLanFolderDraft: (suspend (folderId: String) -> IncludeNetworkFolderDraft?)?
) {
    if (showGroupNameDialog && state.selectedFolders.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismissGroupNameDialog,
            title = { Text(stringResource(R.string.gallery_group_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.gallery_group_folders_summary,
                            state.selectedFolders.size,
                            state.selectedFolders.size
                        ),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = groupNameInput,
                        onValueChange = onGroupNameInputChange,
                        label = { Text(stringResource(R.string.gallery_group_dialog_label)) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = groupNameInput.isNotBlank(),
                    onClick = {
                        viewModel.groupSelectedFoldersUnderParent(groupNameInput)
                        onDismissGroupNameDialog()
                    }
                ) { Text(stringResource(R.string.gallery_group_dialog_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = onDismissGroupNameDialog) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (menuState.isMoreSettingsSheetOpen) {
        val isFoldersView = state.preferences.galleryViewMode == GalleryViewMode.FOLDERS
        GalleryOptionsSheet(
            isFolderDetail = false,
            viewMode = state.preferences.galleryViewMode,
            onSelectViewMode = viewModel::setViewMode,
            sortOption = state.preferences.sortOption,
            onSelectSortOption = viewModel::setSortOption,
            thumbnailFitMode = state.preferences.thumbnailFitMode,
            onSetThumbnailFitMode = viewModel::setThumbnailFitMode,
            gridColumns = if (isFoldersView) state.preferences.folderGridColumns else state.preferences.mediaGridColumns,
            minGridColumns = if (isFoldersView) GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS else GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS,
            maxGridColumns = if (isFoldersView) GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS else GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS,
            onChangeGridColumns = { cols ->
                if (isFoldersView) viewModel.setFolderGridColumns(cols) else viewModel.setMediaGridColumns(cols)
            },
            groupFoldersByType = state.preferences.groupFoldersByMediaType,
            onToggleGroupFoldersByType = { enabled ->
                if (enabled != state.preferences.groupFoldersByMediaType) viewModel.toggleGroupFoldersByMediaType()
            },
            activeMediaFilter = state.mediaFilter,
            onSelectMediaFilter = viewModel::setMediaFilter,
            selectedFolderMediaTag = state.preferences.folderMediaTypeFilter,
            onSelectFolderMediaTag = viewModel::setFolderMediaTypeFilter,
            showHiddenFolders = state.preferences.showHiddenFolders,
            onSetShowHiddenFolders = { targetShow ->
                if (targetShow) {
                    guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                        viewModel.setShowHiddenFolders(true)
                    }
                } else {
                    viewModel.setShowHiddenFolders(false)
                }
            },
            lanGalleryVisibilityPolicy = state.lanGalleryVisibilityPolicy,
            onSetLanGalleryVisibilityPolicy = viewModel::setLanGalleryVisibilityPolicy,
            showUnlockedLanFolders = state.showUnlockedLanFolders,
            onSetShowUnlockedLanFolders = viewModel::setShowUnlockedLanFolders,
            collapseSystemAudioFolders = state.preferences.collapseSystemAudioFolders,
            onSetCollapseSystemAudioFolders = viewModel::setCollapseSystemAudioFolders,
            collapseNestedFolderTrees = state.preferences.collapseNestedFolderTrees,
            onSetCollapseNestedFolderTrees = viewModel::setCollapseNestedFolderTrees,
            subfolderGroupingMaxDepth = state.preferences.subfolderGroupingMaxDepth,
            onSetSubfolderGroupingMaxDepth = viewModel::setSubfolderGroupingMaxDepth,
            folderDetailSubfolderLayout = state.preferences.folderDetailSubfolderLayout,
            onSetFolderDetailSubfolderLayout = viewModel::setFolderDetailSubfolderLayout,
            openedMediaBrightnessMode = settings.openedMediaBrightnessMode,
            onSetOpenedMediaBrightnessMode = viewModel::setOpenedMediaBrightnessMode,
            eligibleFoldersOnly = state.eligibleFoldersOnly,
            onSetEligibleFoldersOnly = viewModel::setGalleryEligibleFoldersOnly,
            onOpenFolderCategoryAndVisibility = {
                val targets = state.selectedFolders.ifEmpty { state.visibleFolders.take(1) }
                if (targets.isNotEmpty()) onOpenFolderRules(targets)
            },
            onOpenManageFolders = onOpenManageFolders,
            onEnterSelectionMode = {
                if (isFoldersView) state.visibleFolders.firstOrNull()?.let { viewModel.toggleFolderSelection(it.bucketId) }
                else viewModel.enterSelectionMode()
            },
            onCreateNewFolder = {
                onNewFolderNameInputChange("")
                onOpenCreateFolderDialog()
            },
            onFindDocumentsAndReceipts = onOpenDocumentsSearch?.let { open -> { open() } }
                ?: onOpenSearch?.let { open -> { open() } },
            onRevealInFileExplorer = if (settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                onOpenInExplorer?.let { open -> { open(null) } }
            } else null,
            onAutoTagLibrary = if (onOpenAutoTagLibrary != null &&
                (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) ||
                    settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO))
            ) {
                { onOpenAutoTagLibrary(emptyList(), "") }
            } else null,
            onOpenPlaces = if (settings.isFeatureVisible(AppFeature.GALLERY_PLACES)) onOpenPlaces else null,
            onOpenRecycleBin = if (onOpenRecycleBin != null && settings.isFeatureVisible(AppFeature.RECYCLE_BIN)) {
                {
                    guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_recycle_bin)) {
                        onOpenRecycleBin()
                    }
                }
            } else null,
            recycleBinEnabled = settings.recycleBinEnabled,
            onOpenHealthScanner = if (settings.isFeatureVisible(AppFeature.HEALTH_SCANNER)) onOpenHealthScanner else null,
            onOpenSettings = onOpenSettings,
            onOpenAllGallerySettings = onOpenGallerySettings ?: onOpenSettings,
            onOpenLicenses = onOpenLicenses,
            onDismiss = { onUpdateMenuState(menuState.onDismissMoreSettingsSheet()) }
        )
    }

    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = onDismissCreateFolderDialog,
            title = { Text(stringResource(R.string.gallery_create_folder_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.gallery_create_folder_location,
                            android.os.Environment.getExternalStorageDirectory().absolutePath
                        ),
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
                        val folderName = newFolderNameInput.trim()
                        onDismissCreateFolderDialog()
                        val target = java.io.File(android.os.Environment.getExternalStorageDirectory(), folderName)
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

    if (showManageFoldersSheet) {
        ManageFoldersSheet(
            allFolders = state.allDiscoveredFolders,
            preferences = state.preferences,
            onSetFilterMode = viewModel::setFilterMode,
            onSetShowHiddenFolders = { show ->
                if (show) {
                    guardPrivacyAction(resources.getString(R.string.nav_privacy_unlock_hidden_folders)) {
                        viewModel.setShowHiddenFolders(true)
                    }
                } else {
                    viewModel.setShowHiddenFolders(false)
                }
            },
            onToggleFolderVisible = viewModel::setFolderVisible,
            onResetFilters = viewModel::resetFolderFilters,
            onDismiss = onDismissManageFolders
        )
    }

    if (showFolderTagSheet && state.selectedFolders.isNotEmpty()) {
        val selectedFolders = state.selectedFolders
        val singleFolder = selectedFolders.singleOrNull()
        FolderTagSheet(
            title = if (singleFolder != null) {
                stringResource(R.string.folder_tag_sheet_title)
            } else {
                stringResource(R.string.folder_tag_sheet_title_multi, selectedFolders.size)
            },
            subtitle = singleFolder?.displayName ?: selectedFolders.joinToString(", ") { it.displayName },
            initialTags = singleFolder?.effectiveTags ?: emptySet(),
            isManualInitially = selectedFolders.any { it.isManualTag },
            onApplyTags = { tags ->
                onDismissFolderTagSheet()
                viewModel.setManualFolderTags(selectedFolders.map { it.bucketId }, tags)
            },
            onResetToAuto = {
                onDismissFolderTagSheet()
                viewModel.setManualFolderTags(selectedFolders.map { it.bucketId }, emptySet())
            },
            onDismiss = onDismissFolderTagSheet
        )
    }

    if (showFolderRulesSheet && folderRulesTargets.isNotEmpty()) {
        val titleText = folderRulesTargets.singleOrNull()?.displayName
            ?: folderRulesTargets.joinToString(", ") { it.displayName }
        FolderCategoryAndVisibilitySheet(
            targetTitle = titleText,
            folderKeys = folderRulesTargets.map { it.bucketId },
            rulesSnapshot = state.folderRulesSnapshot,
            highlightScope = com.danielsapps.suite1337.core.gallery.FolderVisibilityScope.GALLERY,
            onApply = { categoryOverride, visibilityChanges ->
                onDismissFolderRules()
                viewModel.applyFolderCategoryAndVisibilityRules(
                    folderKeys = folderRulesTargets.map { it.bucketId },
                    categoryOverride = categoryOverride,
                    visibilityChanges = visibilityChanges
                )
            },
            onDismiss = onDismissFolderRules
        )
    }

    activeAlbumAction?.let { action ->
        UniversalStorageFolderPickerSheet(
            action = action,
            itemCount = state.selectedItems.size,
            mountRegistry = mountRegistry,
            initialShowHidden = state.preferences.showHiddenFolders,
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
                            R.string.gallery_delete_items_recycle_body,
                            pluralStringResource(R.plurals.common_days_count, settings.recycleBinRetentionDays, settings.recycleBinRetentionDays)
                        )
                    } else {
                        stringResource(R.string.gallery_delete_items_permanent_body)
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

    if (showDeleteFoldersConfirm) {
        val count = state.selectedFolders.size
        AlertDialog(
            onDismissRequest = onDismissDeleteFoldersConfirm,
            title = {
                Text(
                    pluralStringResource(
                        if (settings.isRecycleBinActive) R.plurals.gallery_delete_folders_recycle_title
                        else R.plurals.gallery_delete_folders_permanent_title,
                        count,
                        count
                    )
                )
            },
            text = {
                Text(
                    if (settings.isRecycleBinActive) {
                        stringResource(
                            R.string.gallery_delete_folders_recycle_body,
                            pluralStringResource(R.plurals.common_days_count, settings.recycleBinRetentionDays, settings.recycleBinRetentionDays)
                        )
                    } else {
                        stringResource(R.string.gallery_delete_folders_permanent_body)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { onDismissDeleteFoldersConfirm(); viewModel.deleteSelectedFolders() }) {
                    Text(
                        stringResource(
                            if (settings.isRecycleBinActive) R.string.common_move_to_recycle_bin else R.string.gallery_delete_permanently
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDeleteFoldersConfirm) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    lanContextFolder?.let { folder ->
        val meta = folder.lanMeta
        if (meta != null) {
            LanFolderContextSheet(
                folder = folder,
                onOpen = { onOpenFolder(folder.bucketId, folder.displayName) },
                onRevealInExplorer = { onRevealLanFolderInExplorer?.invoke(meta.mountId, meta.albumRemotePath) },
                onToggleTieToHidden = { checked ->
                    viewModel.setLanFolderTieToHidden(meta.registrationFolderId, checked)
                    onUpdateLanContextFolder(folder.copy(lanMeta = meta.copy(tieToHiddenToggle = checked)))
                },
                onEditSettings = {
                    val loader = onLoadLanFolderDraft
                    if (loader != null) {
                        uiScope.launch { onUpdateLanEditDraft(loader(meta.registrationFolderId)) }
                    }
                },
                onGenerateThumbnails = { viewModel.generateLanFolderThumbnails(folder.bucketId) },
                onRefresh = { viewModel.refreshLanFolder(meta.registrationFolderId, folder.displayName) },
                onRemove = { viewModel.removeLanFolder(meta.registrationFolderId, folder.displayName) },
                onDismiss = { onUpdateLanContextFolder(null) }
            )
        }
    }

    lanEditDraft?.let { draft ->
        IncludeNetworkFolderInGallerySheet(
            draft = draft,
            onSave = { submission ->
                onUpdateLanEditDraft(null)
                val updater = onUpdateLanFolderInclusion
                if (updater != null) {
                    uiScope.launch { updater(draft, submission) }
                }
            },
            onRemove = draft.existingFolderId?.let { regId ->
                {
                    onUpdateLanEditDraft(null)
                    viewModel.removeLanFolder(regId, draft.initialDisplayName)
                }
            },
            onDismiss = { onUpdateLanEditDraft(null) }
        )
    }
}
