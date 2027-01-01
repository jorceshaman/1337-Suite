package com.danielsapps.suite1337.ui.gallery

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.ui.components.SuiteSwitch

/**
 * Everyday Gallery sort fields exposed inside the top-bar Quick Settings dropdown alongside
 * a 1-tap Ascending / Descending direction toggle.
 */
enum class GalleryQuickSortField(@param:StringRes @get:StringRes val labelRes: Int) {
    DATE_TAKEN(R.string.gallery_quick_sort_date_taken),
    DATE_MODIFIED(R.string.gallery_quick_sort_date_modified),
    NAME(R.string.gallery_quick_sort_name),
    FILE_SIZE(R.string.gallery_quick_sort_size),
    RESOLUTION(R.string.gallery_quick_sort_resolution);

    companion object {
        fun fromSortOption(option: GallerySortOption): Pair<GalleryQuickSortField?, Boolean> = when (option) {
            GallerySortOption.DATE_TAKEN_DESC -> DATE_TAKEN to false
            GallerySortOption.DATE_TAKEN_ASC -> DATE_TAKEN to true
            GallerySortOption.DATE_DESC -> DATE_MODIFIED to false
            GallerySortOption.DATE_ASC -> DATE_MODIFIED to true
            GallerySortOption.NAME_ASC -> NAME to true
            GallerySortOption.NAME_DESC -> NAME to false
            GallerySortOption.SIZE_DESC -> FILE_SIZE to false
            GallerySortOption.SIZE_ASC -> FILE_SIZE to true
            GallerySortOption.RESOLUTION_DESC -> RESOLUTION to false
            GallerySortOption.RESOLUTION_ASC -> RESOLUTION to true
            GallerySortOption.MIME_TYPE,
            GallerySortOption.FOLDER_TYPE -> null to true
        }

        fun toSortOption(field: GalleryQuickSortField, ascending: Boolean): GallerySortOption = when (field) {
            GalleryQuickSortField.DATE_TAKEN ->
                if (ascending) GallerySortOption.DATE_TAKEN_ASC else GallerySortOption.DATE_TAKEN_DESC
            GalleryQuickSortField.DATE_MODIFIED ->
                if (ascending) GallerySortOption.DATE_ASC else GallerySortOption.DATE_DESC
            GalleryQuickSortField.NAME ->
                if (ascending) GallerySortOption.NAME_ASC else GallerySortOption.NAME_DESC
            GalleryQuickSortField.FILE_SIZE ->
                if (ascending) GallerySortOption.SIZE_ASC else GallerySortOption.SIZE_DESC
            GalleryQuickSortField.RESOLUTION ->
                if (ascending) GallerySortOption.RESOLUTION_ASC else GallerySortOption.RESOLUTION_DESC
        }

        fun defaultAscendingFor(field: GalleryQuickSortField): Boolean =
            field == GalleryQuickSortField.NAME

        fun toggleDirection(currentOption: GallerySortOption): GallerySortOption {
            val (field, ascending) = fromSortOption(currentOption)
            return if (field != null) {
                toSortOption(field, ascending = !ascending)
            } else {
                GallerySortOption.NAME_DESC
            }
        }
    }
}

val GALLERY_QUICK_MEDIA_FILTERS: List<GalleryMediaFilter> = listOf(
    GalleryMediaFilter.ALL,
    GalleryMediaFilter.PHOTOS,
    GalleryMediaFilter.VIDEOS,
    GalleryMediaFilter.RAW_DNG,
    GalleryMediaFilter.GIF_ANIMATED
)

/**
 * Pure-JVM state machine backing the single top-bar Gallery settings trigger, its Quick Settings
 * dropdown, and the `"More Settings…"` handoff to [GalleryOptionsSheet].
 */
data class GalleryQuickSettingsMenuState(
    val isQuickDropdownOpen: Boolean = false,
    val isMoreSettingsSheetOpen: Boolean = false
) {
    fun onTopBarSettingsButtonClicked(): GalleryQuickSettingsMenuState = copy(
        isQuickDropdownOpen = !isQuickDropdownOpen,
        isMoreSettingsSheetOpen = false
    )

    fun onDismissQuickDropdown(): GalleryQuickSettingsMenuState = copy(
        isQuickDropdownOpen = false
    )

    fun onOpenMoreSettingsClicked(): GalleryQuickSettingsMenuState = GalleryQuickSettingsMenuState(
        isQuickDropdownOpen = false,
        isMoreSettingsSheetOpen = true
    )

    fun onDismissMoreSettingsSheet(): GalleryQuickSettingsMenuState = copy(
        isMoreSettingsSheetOpen = false
    )
}

/**
 * Single top-bar Gallery options button anchored to a compact, accessible Material 3
 * Quick Settings [DropdownMenu] with a `"More Settings…"` footer row handing off to
 * [GalleryOptionsSheet].
 */
@Composable
fun GalleryQuickSettingsMenuBox(
    menuState: GalleryQuickSettingsMenuState,
    onToggleDropdown: () -> Unit,
    onDismissDropdown: () -> Unit,
    onOpenMoreSettings: () -> Unit,
    sortOption: GallerySortOption,
    onSelectSortOption: (GallerySortOption) -> Unit,
    thumbnailFitMode: ThumbnailFitMode,
    onSetThumbnailFitMode: (ThumbnailFitMode) -> Unit,
    gridColumns: Int,
    minGridColumns: Int,
    maxGridColumns: Int,
    onChangeGridColumns: (Int) -> Unit,
    showHiddenFolders: Boolean,
    onSetShowHiddenFolders: ((Boolean) -> Unit)? = null,
    showUnlockedLanFolders: Boolean = true,
    lanGalleryVisibilityPolicy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy =
        com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    onSetShowUnlockedLanFolders: ((Boolean) -> Unit)? = null,
    showQuickMediaFilter: Boolean = false,
    activeMediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
    onSelectMediaFilter: ((GalleryMediaFilter) -> Unit)? = null,
    collapseNestedFolderTrees: Boolean = false,
    onSetCollapseNestedFolderTrees: ((Boolean) -> Unit)? = null,
    subfolderGroupingMaxDepth: Int = 1,
    onSetSubfolderGroupingMaxDepth: ((Int) -> Unit)? = null
) {
    Box {
        IconButton(
            onClick = onToggleDropdown,
            modifier = Modifier.heightIn(min = 48.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = stringResource(R.string.gallery_options_button_desc)
            )
        }

        GalleryQuickSettingsDropdown(
            expanded = menuState.isQuickDropdownOpen,
            onDismissRequest = onDismissDropdown,
            onOpenMoreSettings = onOpenMoreSettings,
            sortOption = sortOption,
            onSelectSortOption = onSelectSortOption,
            thumbnailFitMode = thumbnailFitMode,
            onSetThumbnailFitMode = onSetThumbnailFitMode,
            gridColumns = gridColumns,
            minGridColumns = minGridColumns,
            maxGridColumns = maxGridColumns,
            onChangeGridColumns = onChangeGridColumns,
            showHiddenFolders = showHiddenFolders,
            onSetShowHiddenFolders = onSetShowHiddenFolders,
            showUnlockedLanFolders = showUnlockedLanFolders,
            lanGalleryVisibilityPolicy = lanGalleryVisibilityPolicy,
            onSetShowUnlockedLanFolders = onSetShowUnlockedLanFolders,
            showQuickMediaFilter = showQuickMediaFilter,
            activeMediaFilter = activeMediaFilter,
            onSelectMediaFilter = onSelectMediaFilter,
            collapseNestedFolderTrees = collapseNestedFolderTrees,
            onSetCollapseNestedFolderTrees = onSetCollapseNestedFolderTrees,
            subfolderGroupingMaxDepth = subfolderGroupingMaxDepth,
            onSetSubfolderGroupingMaxDepth = onSetSubfolderGroupingMaxDepth
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GalleryQuickSettingsDropdown(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onOpenMoreSettings: () -> Unit,
    sortOption: GallerySortOption,
    onSelectSortOption: (GallerySortOption) -> Unit,
    thumbnailFitMode: ThumbnailFitMode,
    onSetThumbnailFitMode: (ThumbnailFitMode) -> Unit,
    gridColumns: Int,
    minGridColumns: Int,
    maxGridColumns: Int,
    onChangeGridColumns: (Int) -> Unit,
    showHiddenFolders: Boolean,
    onSetShowHiddenFolders: ((Boolean) -> Unit)? = null,
    showUnlockedLanFolders: Boolean = true,
    lanGalleryVisibilityPolicy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy =
        com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    onSetShowUnlockedLanFolders: ((Boolean) -> Unit)? = null,
    showQuickMediaFilter: Boolean = false,
    activeMediaFilter: GalleryMediaFilter = GalleryMediaFilter.ALL,
    onSelectMediaFilter: ((GalleryMediaFilter) -> Unit)? = null,
    collapseNestedFolderTrees: Boolean = false,
    onSetCollapseNestedFolderTrees: ((Boolean) -> Unit)? = null,
    subfolderGroupingMaxDepth: Int = 1,
    onSetSubfolderGroupingMaxDepth: ((Int) -> Unit)? = null
) {
    val (activeSortField, isAscending) = GalleryQuickSortField.fromSortOption(sortOption)

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.widthIn(min = 280.dp, max = 340.dp)
    ) {
        Text(
            text = stringResource(R.string.gallery_quick_settings_title),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
        )

        if (onSetShowHiddenFolders != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onSetShowHiddenFolders(!showHiddenFolders) }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.gallery_options_show_hidden),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                SuiteSwitch(
                    checked = showHiddenFolders,
                    onCheckedChange = onSetShowHiddenFolders
                )
            }
            if (onSetShowUnlockedLanFolders != null) {
                val lanSwitchEnabled = lanGalleryVisibilityPolicy ==
                    com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(enabled = lanSwitchEnabled) {
                            onSetShowUnlockedLanFolders(!showUnlockedLanFolders)
                        }
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.gallery_quick_show_lan_folders_title),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (lanSwitchEnabled) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(
                        checked = showUnlockedLanFolders && lanSwitchEnabled,
                        onCheckedChange = onSetShowUnlockedLanFolders,
                        enabled = lanSwitchEnabled
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        }

        if (onSetCollapseNestedFolderTrees != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onSetCollapseNestedFolderTrees(!collapseNestedFolderTrees) }
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_gallery_collapse_nested_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                SuiteSwitch(
                    checked = collapseNestedFolderTrees,
                    onCheckedChange = onSetCollapseNestedFolderTrees
                )
            }
            if (onSetSubfolderGroupingMaxDepth != null) {
                val depthLabels = mapOf(
                    0 to stringResource(R.string.gallery_subfolder_depth_0),
                    1 to stringResource(R.string.gallery_subfolder_depth_1),
                    2 to stringResource(R.string.gallery_subfolder_depth_2),
                    3 to stringResource(R.string.gallery_subfolder_depth_3)
                )
                com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow(
                    title = stringResource(R.string.gallery_subfolder_depth_title),
                    options = listOf(0, 1, 2, 3),
                    selectedOption = subfolderGroupingMaxDepth.coerceIn(0, 3),
                    optionLabel = { depthLabels[it] ?: "$it" },
                    onOptionSelected = onSetSubfolderGroupingMaxDepth,
                    enabled = collapseNestedFolderTrees,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        }

        // Thumbnail Fit 1-tap toggle
        Text(
            text = stringResource(R.string.thumbnail_fit_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = thumbnailFitMode == ThumbnailFitMode.SQUARED_CROP,
                onClick = { onSetThumbnailFitMode(ThumbnailFitMode.SQUARED_CROP) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.CropSquare,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.gallery_options_fit_crop),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = thumbnailFitMode == ThumbnailFitMode.NO_CROP,
                onClick = { onSetThumbnailFitMode(ThumbnailFitMode.NO_CROP) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.CropFree,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.gallery_options_fit_full),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }

        // Grid Columns inline - [ N ] + stepper
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.GridView,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.gallery_options_grid_columns),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = { onChangeGridColumns((gridColumns - 1).coerceAtLeast(minGridColumns)) },
                    enabled = gridColumns > minGridColumns,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Remove,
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                IconButton(
                    onClick = { onChangeGridColumns((gridColumns + 1).coerceAtMost(maxGridColumns)) },
                    enabled = gridColumns < maxGridColumns,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = stringResource(R.string.gallery_options_more_columns)
                    )
                }
            }
        }
        Text(
            text = pluralStringResource(R.plurals.common_columns_count, gridColumns, gridColumns),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp)
        )

        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        // Sort By + 1-tap Ascending/Descending toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.gallery_quick_sort_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = { onSelectSortOption(GalleryQuickSortField.toggleDirection(sortOption)) },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Icon(
                    imageVector = if (isAscending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = stringResource(
                        if (isAscending) {
                            R.string.gallery_quick_sort_ascending
                        } else {
                            R.string.gallery_quick_sort_descending
                        }
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            GalleryQuickSortField.entries.forEach { field ->
                val isSelected = activeSortField == field
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        val nextAscending = if (isSelected) {
                            !isAscending
                        } else {
                            GalleryQuickSortField.defaultAscendingFor(field)
                        }
                        onSelectSortOption(GalleryQuickSortField.toSortOption(field, nextAscending))
                    },
                    label = {
                        Text(
                            text = stringResource(field.labelRes),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        // Quick Media Filter (inside FolderDetailScreen, All Media, and Favorites)
        if (showQuickMediaFilter && onSelectMediaFilter != null) {
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text(
                text = stringResource(R.string.gallery_quick_media_filter_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                GALLERY_QUICK_MEDIA_FILTERS.forEach { filter ->
                    val labelRes = when (filter) {
                        GalleryMediaFilter.RAW_DNG -> R.string.gallery_quick_filter_raw
                        GalleryMediaFilter.GIF_ANIMATED -> R.string.gallery_quick_filter_animated
                        else -> filter.labelRes
                    }
                    FilterChip(
                        selected = activeMediaFilter == filter,
                        onClick = { onSelectMediaFilter(filter) },
                        label = {
                            Text(
                                text = stringResource(labelRes),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
        DropdownMenuItem(
            leadingIcon = {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.gallery_quick_more_settings),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            trailingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null
                )
            },
            onClick = onOpenMoreSettings,
            modifier = Modifier.heightIn(min = 48.dp)
        )
    }
}
