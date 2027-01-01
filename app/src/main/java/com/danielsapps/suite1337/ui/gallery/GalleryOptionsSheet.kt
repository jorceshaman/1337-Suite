package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

/**
 * Structured, fully labeled Gallery Options modal sheet used across `GalleryScreen`
 * (Folders & All Media views) and `FolderDetailScreen` (regular folders, rollups, Favorites)
 * so top bars stay uncluttered while every view/sort/filter/folder option shows explicit text.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GalleryOptionsSheet(
    isFolderDetail: Boolean,
    viewMode: GalleryViewMode = GalleryViewMode.FOLDERS,
    onSelectViewMode: ((GalleryViewMode) -> Unit)? = null,
    sortOption: GallerySortOption,
    onSelectSortOption: (GallerySortOption) -> Unit,
    thumbnailFitMode: ThumbnailFitMode,
    onSetThumbnailFitMode: (ThumbnailFitMode) -> Unit,
    gridColumns: Int,
    minGridColumns: Int,
    maxGridColumns: Int,
    onChangeGridColumns: (Int) -> Unit,
    groupFoldersByType: Boolean = false,
    onToggleGroupFoldersByType: ((Boolean) -> Unit)? = null,
    activeMediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
    onSelectMediaFilter: ((GalleryMediaFilter) -> Unit)? = null,
    selectedFolderMediaTag: FolderMediaTag? = null,
    onSelectFolderMediaTag: ((FolderMediaTag?) -> Unit)? = null,
    showHiddenFolders: Boolean = false,
    onSetShowHiddenFolders: ((Boolean) -> Unit)? = null,
    lanGalleryVisibilityPolicy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy =
        com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    onSetLanGalleryVisibilityPolicy: ((com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy) -> Unit)? = null,
    showUnlockedLanFolders: Boolean = true,
    onSetShowUnlockedLanFolders: ((Boolean) -> Unit)? = null,
    collapseSystemAudioFolders: Boolean = true,
    onSetCollapseSystemAudioFolders: ((Boolean) -> Unit)? = null,
    collapseNestedFolderTrees: Boolean = false,
    onSetCollapseNestedFolderTrees: ((Boolean) -> Unit)? = null,
    subfolderGroupingMaxDepth: Int = 1,
    onSetSubfolderGroupingMaxDepth: ((Int) -> Unit)? = null,
    folderDetailSubfolderLayout: com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout =
        com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.TOP_GRID_TILES,
    onSetFolderDetailSubfolderLayout: ((com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout) -> Unit)? = null,
    openedMediaBrightnessMode: com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode =
        com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.SYSTEM_DEFAULT,
    onSetOpenedMediaBrightnessMode: ((com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) -> Unit)? = null,
    eligibleFoldersOnly: Boolean = false,
    onSetEligibleFoldersOnly: ((Boolean) -> Unit)? = null,
    onOpenFolderCategoryAndVisibility: (() -> Unit)? = null,
    onOpenManageFolders: (() -> Unit)? = null,
    onEnterSelectionMode: (() -> Unit)? = null,
    onCreateNewFolder: (() -> Unit)? = null,
    onFindDocumentsAndReceipts: (() -> Unit)? = null,
    onRevealInFileExplorer: (() -> Unit)? = null,
    onAutoTagLibrary: (() -> Unit)? = null,
    onOpenPlaces: (() -> Unit)? = null,
    onOpenRecycleBin: (() -> Unit)? = null,
    recycleBinEnabled: Boolean = true,
    onOpenHealthScanner: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onOpenAllGallerySettings: (() -> Unit)? = null,
    onOpenLicenses: (() -> Unit)? = null,
    onSetFolderTags: (() -> Unit)? = null,
    isFolderPinned: Boolean = false,
    onTogglePinFolder: (() -> Unit)? = null,
    isFolderProtected: Boolean = false,
    onToggleProtectFolder: (() -> Unit)? = null,
    hasCustomFolderCover: Boolean = false,
    onResetFolderCover: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
    var showSortChoices by remember { mutableStateOf(false) }
    var showMediaFilterChoices by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.gallery_more_settings_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 4.dp)
            )

            // ---- Section 1: View & Layout ----
            OptionsSectionHeader(stringResource(R.string.gallery_options_section_view))

            if (!isFolderDetail && onSelectViewMode != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = viewMode == GalleryViewMode.FOLDERS,
                        onClick = { onSelectViewMode(GalleryViewMode.FOLDERS) },
                        label = { Text(stringResource(R.string.view_mode_folders)) },
                        leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = viewMode == GalleryViewMode.ALL_MEDIA,
                        onClick = { onSelectViewMode(GalleryViewMode.ALL_MEDIA) },
                        label = { Text(stringResource(R.string.view_mode_all_media)) },
                        leadingIcon = { Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    )
                }
            }

            OptionsActionRow(
                icon = Icons.AutoMirrored.Filled.Sort,
                label = stringResource(R.string.gallery_options_sort_by),
                subtitle = stringResource(sortOption.labelRes),
                trailingIcon = if (showSortChoices) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                onClick = { showSortChoices = !showSortChoices }
            )
            if (showSortChoices) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GallerySortOption.entries.forEach { option ->
                        FilterChip(
                            selected = sortOption == option,
                            onClick = { onSelectSortOption(option) },
                            label = { Text(stringResource(option.labelRes)) },
                            leadingIcon = if (sortOption == option) {
                                { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null,
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.thumbnail_fit_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp)
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = thumbnailFitMode == ThumbnailFitMode.SQUARED_CROP,
                        onClick = { onSetThumbnailFitMode(ThumbnailFitMode.SQUARED_CROP) },
                        label = { Text(stringResource(R.string.gallery_options_fit_crop)) },
                        leadingIcon = { Icon(Icons.Rounded.CropSquare, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = thumbnailFitMode == ThumbnailFitMode.NO_CROP,
                        onClick = { onSetThumbnailFitMode(ThumbnailFitMode.NO_CROP) },
                        label = { Text(stringResource(R.string.gallery_options_fit_full)) },
                        leadingIcon = { Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Grid Columns +/- Stepper
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Default.GridView, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(
                            text = stringResource(R.string.gallery_options_grid_columns),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = pluralStringResource(R.plurals.common_columns_count, gridColumns, gridColumns),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { onChangeGridColumns((gridColumns - 1).coerceAtLeast(minGridColumns)) },
                        enabled = gridColumns > minGridColumns,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Default.Remove,
                            contentDescription = stringResource(R.string.gallery_options_fewer_columns)
                        )
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        Text(
                            text = "$gridColumns",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    IconButton(
                        onClick = { onChangeGridColumns((gridColumns + 1).coerceAtMost(maxGridColumns)) },
                        enabled = gridColumns < maxGridColumns,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.gallery_options_more_columns)
                        )
                    }
                }
            }

            if (!isFolderDetail && viewMode == GalleryViewMode.FOLDERS && onToggleGroupFoldersByType != null) {
                OptionsSwitchRow(
                    icon = Icons.Default.Category,
                    label = stringResource(R.string.gallery_chip_group_by_type),
                    checked = groupFoldersByType,
                    onCheckedChange = onToggleGroupFoldersByType
                )
            }
            if (onSetFolderDetailSubfolderLayout != null) {
                val layoutLabels = com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.entries
                    .associateWith { stringResource(it.labelRes) }
                com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow(
                    title = stringResource(R.string.gallery_subfolder_layout_title),
                    subtitle = stringResource(R.string.gallery_subfolder_layout_sub),
                    options = com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.entries,
                    selectedOption = folderDetailSubfolderLayout,
                    optionLabel = { layoutLabels[it] ?: it.name },
                    onOptionSelected = onSetFolderDetailSubfolderLayout
                )
            }
            if (onSetOpenedMediaBrightnessMode != null) {
                val brightnessLabels = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.entries
                    .associateWith { stringResource(it.labelRes) }
                val brightnessSubs = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.entries
                    .associateWith { stringResource(it.subtitleRes) }
                com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow(
                    title = stringResource(R.string.settings_opened_brightness_title),
                    subtitle = stringResource(openedMediaBrightnessMode.subtitleRes),
                    options = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.entries,
                    selectedOption = openedMediaBrightnessMode,
                    optionLabel = { brightnessLabels[it] ?: it.name },
                    optionSubtitle = { brightnessSubs[it] },
                    onOptionSelected = onSetOpenedMediaBrightnessMode
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // ---- Section 2: Folders & Filters ----
            OptionsSectionHeader(stringResource(R.string.gallery_options_section_filters))

            if (onSelectMediaFilter != null || onSelectFolderMediaTag != null) {
                val activeLabel = if (!isFolderDetail && viewMode == GalleryViewMode.FOLDERS) {
                    selectedFolderMediaTag?.let { stringResource(it.labelRes) }
                        ?: stringResource(R.string.gallery_options_filter_all)
                } else {
                    stringResource(activeMediaFilter.labelRes)
                }
                OptionsActionRow(
                    icon = Icons.Default.Tune,
                    label = stringResource(R.string.gallery_options_filter_media_types),
                    subtitle = activeLabel,
                    trailingIcon = if (showMediaFilterChoices) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    onClick = { showMediaFilterChoices = !showMediaFilterChoices }
                )
                if (showMediaFilterChoices) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, bottom = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (!isFolderDetail && viewMode == GalleryViewMode.FOLDERS && onSelectFolderMediaTag != null) {
                            FilterChip(
                                selected = selectedFolderMediaTag == null,
                                onClick = { onSelectFolderMediaTag(null) },
                                label = { Text(stringResource(R.string.gallery_options_filter_all)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                            FolderMediaTag.entries.forEach { tag ->
                                FilterChip(
                                    selected = selectedFolderMediaTag == tag,
                                    onClick = { onSelectFolderMediaTag(tag) },
                                    label = { Text(stringResource(tag.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        } else if (onSelectMediaFilter != null) {
                            GalleryMediaFilter.entries.forEach { filter ->
                                FilterChip(
                                    selected = activeMediaFilter == filter,
                                    onClick = { onSelectMediaFilter(filter) },
                                    label = { Text(stringResource(filter.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (onSetShowHiddenFolders != null) {
                OptionsSwitchRow(
                    icon = Icons.Default.Visibility,
                    label = stringResource(R.string.gallery_options_show_hidden),
                    checked = showHiddenFolders,
                    onCheckedChange = onSetShowHiddenFolders
                )
            }
            if (onSetLanGalleryVisibilityPolicy != null) {
                val lanPolicyLabels = com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.entries
                    .associateWith { stringResource(it.titleRes) }
                com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow(
                    title = stringResource(R.string.settings_lan_gallery_policy_title),
                    subtitle = stringResource(lanGalleryVisibilityPolicy.subtitleRes),
                    options = com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.entries,
                    selectedOption = lanGalleryVisibilityPolicy,
                    optionLabel = { lanPolicyLabels[it] ?: it.name },
                    onOptionSelected = onSetLanGalleryVisibilityPolicy
                )
            }
            if (onSetShowUnlockedLanFolders != null &&
                lanGalleryVisibilityPolicy == com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING
            ) {
                OptionsSwitchRow(
                    icon = Icons.Default.FolderOpen,
                    label = stringResource(R.string.gallery_quick_show_lan_folders_title),
                    checked = showUnlockedLanFolders,
                    onCheckedChange = onSetShowUnlockedLanFolders
                )
            }
            if (onSetCollapseSystemAudioFolders != null) {
                OptionsSwitchRow(
                    icon = Icons.Default.MusicNote,
                    label = stringResource(R.string.settings_gallery_collapse_audio_title),
                    checked = collapseSystemAudioFolders,
                    onCheckedChange = onSetCollapseSystemAudioFolders
                )
            }
            if (onSetCollapseNestedFolderTrees != null) {
                OptionsSwitchRow(
                    icon = Icons.Default.Folder,
                    label = stringResource(R.string.settings_gallery_collapse_nested_title),
                    checked = collapseNestedFolderTrees,
                    onCheckedChange = onSetCollapseNestedFolderTrees
                )
                if (onSetSubfolderGroupingMaxDepth != null) {
                    val depthLabels = mapOf(
                        0 to stringResource(R.string.gallery_subfolder_depth_0),
                        1 to stringResource(R.string.gallery_subfolder_depth_1),
                        2 to stringResource(R.string.gallery_subfolder_depth_2),
                        3 to stringResource(R.string.gallery_subfolder_depth_3)
                    )
                    com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow(
                        title = stringResource(R.string.gallery_subfolder_depth_title),
                        subtitle = stringResource(R.string.gallery_subfolder_depth_sub),
                        options = listOf(0, 1, 2, 3),
                        selectedOption = subfolderGroupingMaxDepth.coerceIn(0, 3),
                        optionLabel = { depthLabels[it] ?: "$it" },
                        onOptionSelected = onSetSubfolderGroupingMaxDepth,
                        enabled = collapseNestedFolderTrees
                    )
                }
            }
            if (onSetEligibleFoldersOnly != null) {
                OptionsSwitchRow(
                    icon = Icons.Default.FolderOpen,
                    label = stringResource(R.string.gallery_options_eligible_only),
                    checked = eligibleFoldersOnly,
                    onCheckedChange = onSetEligibleFoldersOnly
                )
            }
            if (onOpenFolderCategoryAndVisibility != null) {
                OptionsActionRow(
                    icon = Icons.Default.Category,
                    label = stringResource(R.string.folder_rules_action_label),
                    onClick = {
                        onDismiss()
                        onOpenFolderCategoryAndVisibility()
                    }
                )
            }
            if (onOpenManageFolders != null) {
                OptionsActionRow(
                    icon = Icons.Default.Tune,
                    label = stringResource(R.string.gallery_menu_manage_folders),
                    onClick = {
                        onDismiss()
                        onOpenManageFolders()
                    }
                )
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            // ---- Section 3: Folder & Library Actions ----
            OptionsSectionHeader(stringResource(R.string.gallery_options_section_actions))

            if (onEnterSelectionMode != null) {
                OptionsActionRow(
                    icon = Icons.Default.CheckBox,
                    label = stringResource(R.string.gallery_options_select),
                    onClick = {
                        onDismiss()
                        onEnterSelectionMode()
                    }
                )
            }
            if (onCreateNewFolder != null) {
                OptionsActionRow(
                    icon = Icons.Default.CreateNewFolder,
                    label = stringResource(R.string.gallery_options_create_folder),
                    onClick = {
                        onDismiss()
                        onCreateNewFolder()
                    }
                )
            }
            if (onFindDocumentsAndReceipts != null) {
                OptionsActionRow(
                    icon = Icons.Default.DocumentScanner,
                    label = stringResource(R.string.gallery_options_find_docs),
                    onClick = {
                        onDismiss()
                        onFindDocumentsAndReceipts()
                    }
                )
            }
            if (onRevealInFileExplorer != null) {
                OptionsActionRow(
                    icon = Icons.Default.FolderOpen,
                    label = stringResource(R.string.gallery_options_reveal_explorer),
                    onClick = {
                        onDismiss()
                        onRevealInFileExplorer()
                    }
                )
            }
            if (onAutoTagLibrary != null) {
                OptionsActionRow(
                    icon = Icons.Default.AutoAwesome,
                    label = stringResource(R.string.ai_autotag_title),
                    onClick = {
                        onDismiss()
                        onAutoTagLibrary()
                    }
                )
            }
            if (onSetFolderTags != null) {
                OptionsActionRow(
                    icon = Icons.AutoMirrored.Filled.Label,
                    label = stringResource(R.string.folder_action_set_tags),
                    onClick = {
                        onDismiss()
                        onSetFolderTags()
                    }
                )
            }
            if (onTogglePinFolder != null) {
                OptionsActionRow(
                    icon = Icons.Default.PushPin,
                    label = stringResource(
                        if (isFolderPinned) R.string.folder_action_unpin_folder else R.string.folder_action_pin_to_top
                    ),
                    onClick = {
                        onDismiss()
                        onTogglePinFolder()
                    }
                )
            }
            if (onToggleProtectFolder != null) {
                OptionsActionRow(
                    icon = Icons.Default.Shield,
                    label = stringResource(
                        if (isFolderProtected) R.string.folder_action_unprotect_scanner else R.string.folder_action_protect_scanner
                    ),
                    onClick = {
                        onDismiss()
                        onToggleProtectFolder()
                    }
                )
            }
            if (hasCustomFolderCover && onResetFolderCover != null) {
                OptionsActionRow(
                    icon = Icons.Default.Image,
                    label = stringResource(R.string.folder_action_reset_cover),
                    onClick = {
                        onDismiss()
                        onResetFolderCover()
                    }
                )
            }
            if (onOpenPlaces != null) {
                OptionsActionRow(
                    icon = Icons.Default.LocationOn,
                    label = stringResource(R.string.drawer_item_gallery_places),
                    onClick = {
                        onDismiss()
                        onOpenPlaces()
                    }
                )
            }
            if (onOpenRecycleBin != null) {
                OptionsActionRow(
                    icon = Icons.Default.DeleteOutline,
                    label = stringResource(
                        if (recycleBinEnabled) R.string.drawer_item_recycle_bin else R.string.gallery_menu_recycle_bin_off
                    ),
                    onClick = {
                        onDismiss()
                        onOpenRecycleBin()
                    }
                )
            }
            if (onOpenHealthScanner != null) {
                OptionsActionRow(
                    icon = Icons.Default.FindInPage,
                    label = stringResource(R.string.drawer_item_health_scanner),
                    onClick = {
                        onDismiss()
                        onOpenHealthScanner()
                    }
                )
            }
            if (onOpenAllGallerySettings != null) {
                OptionsActionRow(
                    icon = Icons.Default.Settings,
                    label = stringResource(R.string.gallery_options_all_gallery_settings),
                    onClick = {
                        onDismiss()
                        onOpenAllGallerySettings()
                    }
                )
            }
            if (onOpenSettings != null) {
                OptionsActionRow(
                    icon = Icons.Default.Settings,
                    label = stringResource(R.string.gallery_menu_app_settings),
                    onClick = {
                        onDismiss()
                        onOpenSettings()
                    }
                )
            }
            if (onOpenLicenses != null) {
                OptionsActionRow(
                    icon = Icons.Default.Gavel,
                    label = stringResource(R.string.gallery_menu_about_licenses),
                    onClick = {
                        onDismiss()
                        onOpenLicenses()
                    }
                )
            }
        }
    }
}

@Composable
private fun OptionsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
    )
}

@Composable
private fun OptionsActionRow(
    icon: ImageVector,
    label: String,
    subtitle: String? = null,
    trailingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (trailingIcon != null) {
            Icon(imageVector = trailingIcon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun OptionsSwitchRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        SuiteSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

internal fun FolderFilterMode.isIncludeOnly(): Boolean = this == FolderFilterMode.INCLUDE_ONLY_MODE
