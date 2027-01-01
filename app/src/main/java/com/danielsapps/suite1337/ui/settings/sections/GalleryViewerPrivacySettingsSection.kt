package com.danielsapps.suite1337.ui.settings.sections

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.ui.gallery.HiddenFoldersAccessBanner
import com.danielsapps.suite1337.ui.settings.ExplorerPrivacySettingsSection
import com.danielsapps.suite1337.ui.settings.HiddenFoldersAutoHidePolicyCard
import com.danielsapps.suite1337.ui.settings.SettingsSectionCard
import com.danielsapps.suite1337.ui.settings.SettingsSwitchRow
import com.danielsapps.suite1337.ui.settings.VideoControlsAutoHideDelayCard
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.settings.settingsQueryMatches

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GalleryViewerPrivacySettingsSection(
    settings: AppSettings,
    folders: List<GalleryFolder>,
    onSetViewMode: (GalleryViewMode) -> Unit,
    onSetFolderGridColumns: (Int) -> Unit,
    onSetMediaGridColumns: (Int) -> Unit,
    onSetThumbnailFitMode: (ThumbnailFitMode) -> Unit,
    onAddNomediaSafTree: (Uri) -> Unit,
    onRefreshGalleryMedia: () -> Unit,
    onSetSortOption: (GallerySortOption) -> Unit,
    onSetShowHiddenFolders: (Boolean) -> Unit,
    onSetHiddenFoldersAutoHidePolicy: (HiddenFoldersAutoHidePolicy) -> Unit,
    onSetLanGalleryVisibilityPolicy: (com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy) -> Unit = {},
    onSetVideoControlsAutoHideSeconds: (Int) -> Unit,
    onSetOpenedMediaBrightnessMode: (com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) -> Unit = {},
    onSetOpenedMediaCustomBrightnessPercent: (Int) -> Unit = {},
    onSetCollapseSystemAudioFolders: (Boolean) -> Unit,
    onSetCollapseNestedFolderTrees: (Boolean) -> Unit,
    onSetSubfolderGroupingMaxDepth: (Int) -> Unit = {},
    onSetFolderDetailSubfolderLayout: (com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout) -> Unit = {},
    onSetRecycleBinEnabled: (Boolean) -> Unit,
    onSetRecycleBinRetentionDays: (Int) -> Unit,
    onSetProtectedFolder: (String, Boolean) -> Unit,
    onResetFolderFilters: () -> Unit,
    onSetRequirePrivacyAuth: (Boolean) -> Unit,
    q: String
) {
    if (settingsQueryMatches(q, "gallery", "recycle bin", "trash", "hidden", "nomedia", "lan", "network", "smb", "nas", "grid", "sort", "protected", "folder", "auto-hide", "autohide", "delay", "controls", "thumbnail", "fit", "crop", "brightness", "zoom", "vlc")) {
        val viewLabels = GalleryViewMode.entries.associateWith { stringResource(it.labelRes) }
        val fitLabels = ThumbnailFitMode.entries.associateWith { stringResource(it.labelRes) }
        val sortLabels = GallerySortOption.entries.associateWith { stringResource(it.labelRes) }
        val folderColsOptions = (GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS..GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS).toList()
        val folderColsLabels = folderColsOptions.associateWith { pluralStringResource(R.plurals.common_columns_count, it, it) }
        val mediaColsOptions = (GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS..GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS).toList()
        val mediaColsLabels = mediaColsOptions.associateWith { pluralStringResource(R.plurals.common_columns_count, it, it) }
        val retentionOptions = listOf(7, 14, 30)
        val retentionLabels = retentionOptions.associateWith { pluralStringResource(R.plurals.common_days_count, it, it) }

        SettingsSectionCard(title = stringResource(R.string.settings_gallery_section_title)) {
            SettingsDropdownRow(
                title = stringResource(R.string.settings_gallery_view_mode),
                options = GalleryViewMode.entries,
                selectedOption = settings.galleryViewMode,
                optionLabel = { viewLabels[it] ?: it.name },
                onOptionSelected = onSetViewMode
            )
            SettingsDropdownRow(
                title = stringResource(R.string.thumbnail_fit_label),
                options = ThumbnailFitMode.entries,
                selectedOption = settings.thumbnailFitMode,
                optionLabel = { fitLabels[it] ?: it.name },
                onOptionSelected = onSetThumbnailFitMode
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_gallery_folder_columns),
                options = folderColsOptions,
                selectedOption = folderColsOptions.firstOrNull { it == settings.folderGridColumns } ?: GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS,
                optionLabel = { folderColsLabels[it] ?: it.toString() },
                onOptionSelected = onSetFolderGridColumns
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_gallery_media_columns),
                options = mediaColsOptions,
                selectedOption = mediaColsOptions.firstOrNull { it == settings.mediaGridColumns } ?: GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
                optionLabel = { mediaColsLabels[it] ?: it.toString() },
                onOptionSelected = onSetMediaGridColumns
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_gallery_sort_order),
                options = GallerySortOption.entries,
                selectedOption = settings.sortOption,
                optionLabel = { sortLabels[it] ?: it.name },
                onOptionSelected = onSetSortOption
            )

            SettingsSwitchRow(
                title = stringResource(R.string.setup_card_hidden_folders_title),
                subtitle = "${stringResource(R.string.settings_gallery_show_hidden_sub)} ${stringResource(R.string.settings_gallery_show_hidden_session_note)}",
                checked = settings.showHiddenFolders,
                onCheckedChange = onSetShowHiddenFolders
            )
            HiddenFoldersAccessBanner(
                hiddenFoldersEnabled = settings.isHiddenFoldersFeatureEnabled,
                onAccessMayHaveChanged = onRefreshGalleryMedia,
                onSafTreePicked = onAddNomediaSafTree,
                onWillLaunchExternalSystemUi = LocalMarkTransientSystemLaunch.current
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_gallery_collapse_audio_title),
                subtitle = stringResource(R.string.settings_gallery_collapse_audio_sub),
                checked = settings.collapseSystemAudioFolders,
                onCheckedChange = onSetCollapseSystemAudioFolders
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_gallery_collapse_nested_title),
                subtitle = stringResource(R.string.settings_gallery_collapse_nested_sub),
                checked = settings.collapseNestedFolderTrees,
                onCheckedChange = onSetCollapseNestedFolderTrees
            )
            val depthLabels = mapOf(
                0 to stringResource(R.string.gallery_subfolder_depth_0),
                1 to stringResource(R.string.gallery_subfolder_depth_1),
                2 to stringResource(R.string.gallery_subfolder_depth_2),
                3 to stringResource(R.string.gallery_subfolder_depth_3)
            )
            SettingsDropdownRow(
                title = stringResource(R.string.gallery_subfolder_depth_title),
                subtitle = stringResource(R.string.gallery_subfolder_depth_sub),
                options = listOf(0, 1, 2, 3),
                selectedOption = settings.subfolderGroupingMaxDepth.coerceIn(0, 3),
                optionLabel = { depthLabels[it] ?: "$it" },
                onOptionSelected = onSetSubfolderGroupingMaxDepth,
                enabled = settings.collapseNestedFolderTrees
            )
            val subfolderLayoutLabels = com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.entries
                .associateWith { stringResource(it.labelRes) }
            SettingsDropdownRow(
                title = stringResource(R.string.gallery_subfolder_layout_title),
                subtitle = stringResource(R.string.gallery_subfolder_layout_sub),
                options = com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.entries,
                selectedOption = settings.folderDetailSubfolderLayout,
                optionLabel = { subfolderLayoutLabels[it] ?: it.name },
                onOptionSelected = onSetFolderDetailSubfolderLayout
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            SettingsSwitchRow(
                title = stringResource(R.string.settings_gallery_recycle_bin_title),
                subtitle = if (settings.recycleBinEnabled) {
                    pluralStringResource(R.plurals.settings_recycle_bin_on_subtitle, settings.recycleBinRetentionDays, settings.recycleBinRetentionDays)
                } else {
                    stringResource(R.string.settings_gallery_recycle_bin_off)
                },
                checked = settings.recycleBinEnabled,
                onCheckedChange = onSetRecycleBinEnabled
            )
            if (settings.recycleBinEnabled) {
                SettingsDropdownRow(
                    title = stringResource(R.string.settings_gallery_recycle_retention),
                    options = retentionOptions,
                    selectedOption = retentionOptions.firstOrNull { it == settings.recycleBinRetentionDays } ?: 30,
                    optionLabel = { retentionLabels[it] ?: it.toString() },
                    onOptionSelected = onSetRecycleBinRetentionDays
                )
            }

            if (folders.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(
                        text = stringResource(R.string.settings_gallery_protected_folders),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    folders.take(20).forEach { folder ->
                        val isProt = folder.bucketId in settings.protectedBucketIds
                        FilterChip(
                            selected = isProt,
                            onClick = { onSetProtectedFolder(folder.bucketId, !isProt) },
                            label = { Text(folder.displayName) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            OutlinedButton(
                onClick = onResetFolderFilters,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.settings_gallery_reset_filters))
            }
        }

        HiddenFoldersAutoHidePolicyCard(
            selectedPolicy = settings.hiddenFoldersAutoHidePolicy,
            onSelectPolicy = onSetHiddenFoldersAutoHidePolicy
        )
        val lanVisibilityLabels = com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.entries
            .associateWith { stringResource(it.titleRes) }
        SettingsSectionCard(title = stringResource(R.string.settings_lan_gallery_policy_title)) {
            SettingsDropdownRow(
                title = stringResource(R.string.settings_lan_gallery_policy_title),
                subtitle = stringResource(settings.lanGalleryVisibilityPolicy.subtitleRes),
                options = com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.entries,
                selectedOption = settings.lanGalleryVisibilityPolicy,
                optionLabel = { lanVisibilityLabels[it] ?: it.name },
                onOptionSelected = onSetLanGalleryVisibilityPolicy
            )
        }
        VideoControlsAutoHideDelayCard(
            currentSeconds = settings.videoControlsAutoHideSeconds,
            onSelectSeconds = onSetVideoControlsAutoHideSeconds
        )
        com.danielsapps.suite1337.ui.settings.OpenedMediaBrightnessCard(
            mode = settings.openedMediaBrightnessMode,
            customPercent = settings.openedMediaCustomBrightnessPercent,
            onSelectMode = onSetOpenedMediaBrightnessMode,
            onSelectCustomPercent = onSetOpenedMediaCustomBrightnessPercent
        )
    }

    ExplorerPrivacySettingsSection(
        settings = settings,
        onSetRequirePrivacyAuth = onSetRequirePrivacyAuth,
        shizukuStatus = com.danielsapps.suite1337.core.explorer.privileged.ShizukuStatus.DISABLED,
        shizukuError = null,
        rootStatus = com.danielsapps.suite1337.core.explorer.privileged.RootStatus.DISABLED,
        rootError = null,
        hasAllFilesAccess = false,
        onOpenAllFilesAccessSettings = {},
        onSetExplorerEnableShizuku = {},
        onRequestOrConnectShizuku = {},
        onDisconnectShizuku = {},
        onSetExplorerEnableRoot = {},
        onVerifyAndConnectRoot = {},
        onDisconnectRoot = {},
        onOpenLanFileServer = null,
        q = q,
        showExplorerCard = false,
        showPrivacyCard = true
    )
}
