package com.danielsapps.suite1337.ui.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.ExplorerViewMode
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.storage.StorageAnalysisReport
import com.danielsapps.suite1337.core.storage.StorageBucketId
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.SettingsSectionCard
import com.danielsapps.suite1337.ui.settings.SettingsSwitchRow
import com.danielsapps.suite1337.ui.settings.StoragePrivacySettingsSection
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.settings.settingsQueryMatches

@Composable
internal fun StorageExportsSettingsSection(
    settings: AppSettings,
    storageReport: StorageAnalysisReport?,
    isScanningStorage: Boolean,
    storageStatusMessage: UiText?,
    onRefreshStorage: () -> Unit,
    onClearStorageBucket: (StorageBucketId) -> Unit,
    onClearAllSafeCaches: () -> Unit,
    onPickCustomExportFolder: () -> Unit,
    onResetExportFolder: () -> Unit,
    onSaveFilenameTemplate: (String) -> Unit,
    onSelectCollisionRule: (ExportCollisionRule) -> Unit,
    onRerunSetupWizard: (() -> Unit)?,
    serverConfigs: Map<RemoteServiceId, RemoteServiceConfig>,
    onSetAutoUploadExportsEnabled: (Boolean) -> Unit,
    onSetAutoUploadTargetServiceId: (String?) -> Unit,
    onSetAutoUploadRemotePath: (String) -> Unit,
    onOpenOnnxModelManager: (() -> Unit)?,
    onOpenThumbnailDatabases: (() -> Unit)?,
    onSetExplorerBackScrollBehavior: (ExplorerBackScrollBehavior) -> Unit,
    onSetExplorerViewMode: (String) -> Unit,
    onSetExplorerSort: (String, Boolean, Boolean) -> Unit,
    onSetDefaultVideoCodec: (VideoCodecOption) -> Unit,
    onSetDefaultAudioCodec: (AudioCodecOption) -> Unit,
    onSetDefaultImageFormat: (ImageOutputFormat) -> Unit,
    onSetStrictSizeCapDefault: (Boolean) -> Unit,
    onSetSaveSmartShareToGalleryDefault: (Boolean) -> Unit,
    onSetEnableCustomFfmpegConsole: (Boolean) -> Unit,
    q: String,
    onSetGenerateHashesWithThumbnails: (Boolean) -> Unit = {},
    onSetThumbHashScopeMode: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) -> Unit = {},
    onSetThumbHashFullReadThreshold: (com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) -> Unit = {},
) {
    if (settingsQueryMatches(q, "explorer", "back", "scroll", "position", "top", "previous", "view", "sort", "folders first", "ascending", "list", "grid")) {
        val backLabels = mapOf(
            ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT to stringResource(R.string.settings_explorer_back_scroll_previous),
            ExplorerBackScrollBehavior.SCROLL_TO_TOP to stringResource(R.string.settings_explorer_back_scroll_top)
        )
        val viewLabels = mapOf(
            ExplorerViewMode.DETAILED_LIST to stringResource(R.string.settings_explorer_view_detailed),
            ExplorerViewMode.COMPACT_LIST to stringResource(R.string.settings_explorer_view_compact),
            ExplorerViewMode.GRID to stringResource(R.string.settings_explorer_view_grid)
        )
        val sortLabels = mapOf(
            ExplorerSortField.NAME to stringResource(R.string.settings_explorer_sort_name),
            ExplorerSortField.NATURAL_NUMERIC to stringResource(R.string.settings_explorer_sort_natural),
            ExplorerSortField.DATE to stringResource(R.string.settings_explorer_sort_date),
            ExplorerSortField.SIZE to stringResource(R.string.settings_explorer_sort_size),
            ExplorerSortField.EXTENSION to stringResource(R.string.settings_explorer_sort_extension)
        )
        val currentView = runCatching { ExplorerViewMode.valueOf(settings.explorerViewMode) }
            .getOrDefault(ExplorerViewMode.COMPACT_LIST)
        val currentSort = runCatching { ExplorerSortField.valueOf(settings.explorerSortField) }
            .getOrDefault(ExplorerSortField.NATURAL_NUMERIC)

        SettingsSectionCard(title = stringResource(R.string.settings_explorer_defaults_card_title)) {
            SettingsDropdownRow(
                title = stringResource(R.string.settings_explorer_back_scroll_title),
                subtitle = stringResource(R.string.settings_explorer_back_scroll_sub),
                options = ExplorerBackScrollBehavior.entries,
                selectedOption = settings.explorerBackScrollBehavior,
                optionLabel = { backLabels[it] ?: it.name },
                onOptionSelected = onSetExplorerBackScrollBehavior
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_explorer_default_view_title),
                options = ExplorerViewMode.entries,
                selectedOption = currentView,
                optionLabel = { viewLabels[it] ?: it.label },
                onOptionSelected = { onSetExplorerViewMode(it.name) }
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_explorer_default_sort_title),
                options = ExplorerSortField.entries,
                selectedOption = currentSort,
                optionLabel = { sortLabels[it] ?: it.label },
                onOptionSelected = { onSetExplorerSort(it.name, settings.explorerSortAscending, settings.explorerFoldersFirst) }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_explorer_sort_ascending_title),
                subtitle = stringResource(R.string.settings_explorer_sort_ascending_sub),
                checked = settings.explorerSortAscending,
                onCheckedChange = { onSetExplorerSort(currentSort.name, it, settings.explorerFoldersFirst) }
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_explorer_folders_first_title),
                subtitle = stringResource(R.string.settings_explorer_folders_first_sub),
                checked = settings.explorerFoldersFirst,
                onCheckedChange = { onSetExplorerSort(currentSort.name, settings.explorerSortAscending, it) }
            )
        }
    }

    StoragePrivacySettingsSection(
        settings = settings,
        storageReport = storageReport,
        isScanningStorage = isScanningStorage,
        storageStatusMessage = storageStatusMessage,
        onRefreshStorage = onRefreshStorage,
        onClearStorageBucket = onClearStorageBucket,
        onClearAllSafeCaches = onClearAllSafeCaches,
        onPickCustomExportFolder = onPickCustomExportFolder,
        onResetExportFolder = onResetExportFolder,
        onSaveFilenameTemplate = onSaveFilenameTemplate,
        onSelectCollisionRule = onSelectCollisionRule,
        onRerunSetupWizard = onRerunSetupWizard,
        serverConfigs = serverConfigs,
        onSetAutoUploadExportsEnabled = onSetAutoUploadExportsEnabled,
        onSetAutoUploadTargetServiceId = onSetAutoUploadTargetServiceId,
        onSetAutoUploadRemotePath = onSetAutoUploadRemotePath,
        onOpenOnnxModelManager = onOpenOnnxModelManager,
        onOpenThumbnailDatabases = onOpenThumbnailDatabases,
        q = q
    )

    if (settingsQueryMatches(q, "hash", "hashes", "sha256", "sha-256", "1337hash", "sample", "192", "thumbnail", "duplicate", "threshold", "calculate")) {
        SettingsSectionCard(title = stringResource(R.string.thumb_hash_toggle_title)) {
            com.danielsapps.suite1337.ui.settings.components.ThumbHashSettingsControls(
                enabled = settings.generateHashesWithThumbnails,
                scopeMode = settings.thumbHashScopeMode,
                fullReadThreshold = settings.thumbHashFullReadThreshold,
                onSetEnabled = onSetGenerateHashesWithThumbnails,
                onSetScopeMode = onSetThumbHashScopeMode,
                onSetFullReadThreshold = onSetThumbHashFullReadThreshold,
            )
        }
    }

    if (settingsQueryMatches(q, "edit", "codec", "h264", "hevc", "aac", "mp3", "jpeg", "webp", "smart share", "strict", "size")) {
        val videoOptions = listOf(VideoCodecOption.H264, VideoCodecOption.HEVC, VideoCodecOption.MATCH_SOURCE)
        val audioOptions = listOf(AudioCodecOption.AAC, AudioCodecOption.MP3, AudioCodecOption.OPUS)
        val videoLabels = videoOptions.associateWith { stringResource(it.labelRes) }
        val audioLabels = audioOptions.associateWith { stringResource(it.labelRes) }
        val imageLabels = ImageOutputFormat.entries.associateWith { stringResource(it.labelRes) }

        SettingsSectionCard(title = stringResource(R.string.settings_editing_section_title)) {
            SettingsDropdownRow(
                title = stringResource(R.string.settings_editing_video_codec),
                options = videoOptions,
                selectedOption = videoOptions.firstOrNull { it == settings.defaultVideoCodec } ?: VideoCodecOption.H264,
                optionLabel = { videoLabels[it] ?: it.name },
                onOptionSelected = onSetDefaultVideoCodec
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_editing_audio_codec),
                options = audioOptions,
                selectedOption = audioOptions.firstOrNull { it == settings.defaultAudioCodec } ?: AudioCodecOption.AAC,
                optionLabel = { audioLabels[it] ?: it.name },
                onOptionSelected = onSetDefaultAudioCodec
            )
            SettingsDropdownRow(
                title = stringResource(R.string.settings_editing_image_format),
                options = ImageOutputFormat.entries,
                selectedOption = settings.defaultImageFormat,
                optionLabel = { imageLabels[it] ?: it.name },
                onOptionSelected = onSetDefaultImageFormat
            )
            SettingsSwitchRow(
                title = stringResource(R.string.settings_editing_strict_cap_title),
                subtitle = stringResource(R.string.settings_editing_strict_cap_sub),
                checked = settings.strictSizeCapDefault,
                onCheckedChange = onSetStrictSizeCapDefault
            )
            if (settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_editing_smart_share_save_title),
                    subtitle = stringResource(R.string.settings_editing_smart_share_save_sub),
                    checked = settings.saveSmartShareToGalleryDefault,
                    onCheckedChange = onSetSaveSmartShareToGalleryDefault
                )
            }
            if (settings.isFeatureVisible(AppFeature.CUSTOM_FFMPEG_CONSOLE)) {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_editing_ffmpeg_console_title),
                    subtitle = stringResource(R.string.settings_editing_ffmpeg_console_sub),
                    checked = settings.enableCustomFfmpegConsole,
                    onCheckedChange = onSetEnableCustomFfmpegConsole
                )
            }
        }
    }
}
