package com.danielsapps.suite1337.core.backup

import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppThemeMode
import com.danielsapps.suite1337.core.settings.AudiobookSmartRewindMode
import com.danielsapps.suite1337.core.settings.DuplicateSelectionStrategy
import com.danielsapps.suite1337.core.settings.ExplorerBackScrollBehavior
import com.danielsapps.suite1337.core.settings.ExportCollisionRule
import com.danielsapps.suite1337.core.settings.HiddenFoldersAutoHidePolicy
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.core.settings.RemoteAiTierPreference
import com.danielsapps.suite1337.core.settings.SkipSilenceThresholdMode

internal object SuiteBackupSettingsCodec {

    fun encodeAppSettings(s: AppSettings): ImmichJsonObject = ImmichJson.obj(
        "hasCompletedSetup" to s.hasCompletedSetup,
        "aiModelSelectionAuto" to s.aiModelSelectionAuto,
        "preferredAiModelsByCapability" to encodeStringMap(s.preferredAiModelsByCapability),
        "allowMobileDataTransfers" to s.allowMobileDataTransfers,
        "autoTagNewPhotosWhenCharging" to s.autoTagNewPhotosWhenCharging,
        "idleScreenshotOcrIndexingEnabled" to s.idleScreenshotOcrIndexingEnabled,
        "autoStripGpsSerialsOnShare" to s.autoStripGpsSerialsOnShare,
        "allowByokCloudAi" to s.allowByokCloudAi,
        "hardBlockCloudAi" to s.hardBlockCloudAi,
        "showAllFeatures" to s.showAllFeatures,
        "hiddenFeatureIds" to ImmichJson.arr(s.hiddenFeatureIds.toList()),
        "defaultStartDestination" to s.defaultStartDestination,
        "appThemeMode" to s.appThemeMode.name,
        "drawerSectionOrder" to ImmichJson.arr(s.drawerSectionOrder),
        "drawerSubItemOrder" to ImmichJson.obj(
            *s.drawerSubItemOrder.entries.map { (k, v) -> k to ImmichJson.arr(v) }.toTypedArray(),
        ),
        "expandedDrawerGroupIds" to ImmichJson.arr(s.expandedDrawerGroupIds.toList()),
        "galleryViewMode" to s.galleryViewMode.name,
        "showHiddenFolders" to false,
        "hiddenFoldersAutoHidePolicy" to s.hiddenFoldersAutoHidePolicy.name,
        "lanGalleryVisibilityPolicy" to s.lanGalleryVisibilityPolicy.name,
        "showUnlockedLanFolders" to s.showUnlockedLanFolders,
        "videoControlsAutoHideSeconds" to s.videoControlsAutoHideSeconds,
        "openedMediaBrightnessMode" to s.openedMediaBrightnessMode.name,
        "openedMediaCustomBrightnessPercent" to s.openedMediaCustomBrightnessPercent,
        "rememberedViewerBrightnessPercent" to s.rememberedViewerBrightnessPercent,
        "videoHorizontalDragSeekEnabled" to s.videoHorizontalDragSeekEnabled,
        "allowVolumeKeyBoostOver100" to s.allowVolumeKeyBoostOver100,
        "requirePrivacyAuth" to s.requirePrivacyAuth,
        "filterMode" to s.filterMode.name,
        "excludedBucketIds" to ImmichJson.arr(s.excludedBucketIds.toList()),
        "includedBucketIds" to ImmichJson.arr(s.includedBucketIds.toList()),
        "protectedBucketIds" to ImmichJson.arr(s.protectedBucketIds.toList()),
        "pinnedBucketIds" to ImmichJson.arr(s.pinnedBucketIds.toList()),
        "favoriteUris" to ImmichJson.arr(s.favoriteUris.toList()),
        "customFolderCovers" to encodeStringMap(s.customFolderCovers),
        "folderMediaTypeFilter" to s.folderMediaTypeFilter?.name,
        "groupFoldersByMediaType" to s.groupFoldersByMediaType,
        "collapseSystemAudioFolders" to s.collapseSystemAudioFolders,
        "collapseNestedFolderTrees" to s.collapseNestedFolderTrees,
        "subfolderGroupingMaxDepth" to s.subfolderGroupingMaxDepth,
        "folderDetailSubfolderLayout" to s.folderDetailSubfolderLayout.name,
        "userFolderGroups" to ImmichJson.arr(s.userFolderGroups.toList()),
        "manualFolderTagSets" to ImmichJson.obj(
            *s.manualFolderTagSets.entries.map { (k, tags) ->
                k to ImmichJson.arr(tags.map { it.name })
            }.toTypedArray(),
        ),
        "folderGridColumns" to s.folderGridColumns,
        "mediaGridColumns" to s.mediaGridColumns,
        "gridColumns" to s.mediaGridColumns,
        "thumbnailFitMode" to s.thumbnailFitMode.name,
        "sortOption" to s.sortOption.name,
        "recycleBinEnabled" to s.recycleBinEnabled,
        "recycleBinRetentionDays" to s.recycleBinRetentionDays,
        "customExportTreeUri" to s.customExportTreeUri,
        "customExportDisplayName" to s.customExportDisplayName,
        "exportFilenameTemplate" to s.exportFilenameTemplate,
        "exportCollisionRule" to s.exportCollisionRule.name,
        "autoUploadExportsEnabled" to s.autoUploadExportsEnabled,
        "autoUploadTargetServiceId" to s.autoUploadTargetServiceId,
        "autoUploadRemotePath" to s.autoUploadRemotePath,
        "defaultVideoCodec" to s.defaultVideoCodec.name,
        "defaultAudioCodec" to s.defaultAudioCodec.name,
        "defaultImageFormat" to s.defaultImageFormat.name,
        "strictSizeCapDefault" to s.strictSizeCapDefault,
        "saveSmartShareToGalleryDefault" to s.saveSmartShareToGalleryDefault,
        "enableCustomFfmpegConsole" to s.enableCustomFfmpegConsole,
        "defaultPlayerEngine" to s.defaultPlayerEngine.name,
        "autoPipEnabled" to s.autoPipEnabled,
        "backgroundAudioEnabled" to s.backgroundAudioEnabled,
        "midiSoundFontPath" to s.midiSoundFontPath,
        "midiSoundFontDisplayName" to s.midiSoundFontDisplayName,
        "scanExactDuplicatesDefault" to s.scanExactDuplicatesDefault,
        "scanSimilarPhotosDefault" to s.scanSimilarPhotosDefault,
        "scanCorruptFilesDefault" to s.scanCorruptFilesDefault,
        "deepCorruptDecodeDefault" to s.deepCorruptDecodeDefault,
        "defaultDuplicateStrategy" to s.defaultDuplicateStrategy.name,
        "explorerOpenTabsRaw" to s.explorerOpenTabsRaw,
        "explorerHomeTabsRaw" to s.explorerHomeTabsRaw,
        "explorerActiveTabIndex" to s.explorerActiveTabIndex,
        "explorerBookmarksRaw" to s.explorerBookmarksRaw,
        "explorerSafMountsRaw" to s.explorerSafMountsRaw,
        "explorerViewMode" to s.explorerViewMode,
        "explorerSortField" to s.explorerSortField,
        "explorerSortAscending" to s.explorerSortAscending,
        "explorerFoldersFirst" to s.explorerFoldersFirst,
        "explorerShowHiddenFiles" to s.explorerShowHiddenFiles,
        "explorerBackScrollBehavior" to s.explorerBackScrollBehavior.name,
        "explorerRemoteThumbMode" to s.explorerRemoteThumbMode,
        "explorerShowThumbnails" to s.explorerShowThumbnails,
        "thumbnailsRootFolderPath" to s.thumbnailsRootFolderPath,
        "generateHashesWithThumbnails" to s.generateHashesWithThumbnails,
        "thumbHashScopeMode" to s.thumbHashScopeMode.name,
        "thumbHashFullReadThreshold" to s.thumbHashFullReadThreshold.name,
        "defaultSyncUseHashVerification" to s.defaultSyncUseHashVerification,
        "defaultSyncIgnoreDuplicateHashFiles" to s.defaultSyncIgnoreDuplicateHashFiles,
        "defaultSameNameDifferentHashPolicy" to s.defaultSameNameDifferentHashPolicy,
        "explorerEnableShizuku" to s.explorerEnableShizuku,
        "explorerEnableRoot" to s.explorerEnableRoot,
        "cryptomatorBookmarksRaw" to s.cryptomatorBookmarksRaw,
        "renamePresetsRaw" to s.renamePresetsRaw,
        "externalAutomationEnabled" to s.externalAutomationEnabled,
        "automationAllowSyncPair" to s.automationAllowSyncPair,
        "automationAllowAiWorkflow" to s.automationAllowAiWorkflow,
        "automationAllowLocalServer" to s.automationAllowLocalServer,
        "lanServerScopedRootPath" to s.lanServerScopedRootPath,
        "lanServerEnableFtp" to s.lanServerEnableFtp,
        "lanServerFtpPort" to s.lanServerFtpPort,
        "lanServerRequireFtpsTls" to s.lanServerRequireFtpsTls,
        "lanServerEnableWebDav" to s.lanServerEnableWebDav,
        "lanServerWebDavPort" to s.lanServerWebDavPort,
        "lanServerEnableSmb" to s.lanServerEnableSmb,
        "lanServerSmbPort" to s.lanServerSmbPort,
        "lanServerSmbShareName" to s.lanServerSmbShareName,
        "lanServerReadOnly" to s.lanServerReadOnly,
        "lanServerRequireAuth" to s.lanServerRequireAuth,
        "lanServerAllowAnonymousRead" to s.lanServerAllowAnonymousRead,
        "lanServerIdleTimeoutMinutes" to s.lanServerIdleTimeoutMinutes,
        "lanServerRootPortForwarding" to s.lanServerRootPortForwarding,
        "musicAllowedFolderBuckets" to ImmichJson.arr(s.musicAllowedFolderBuckets.toList()),
        "musicHiddenArtists" to ImmichJson.arr(s.musicHiddenArtists.toList()),
        "musicHiddenAlbums" to ImmichJson.arr(s.musicHiddenAlbums.toList()),
        "musicSourceFilter" to s.musicSourceFilter,
        "musicSurfaceGroupByGenre" to s.musicSurfaceGroupByGenre,
        "navidromeWifiStreamQuality" to s.navidromeWifiStreamQuality,
        "navidromeRemoteStreamQuality" to s.navidromeRemoteStreamQuality,
        "streamReadAheadBufferSec" to s.streamReadAheadBufferSec,
        "navidromeOfflineCacheCapGb" to s.navidromeOfflineCacheCapGb,
        "musicEqUserPresetsJson" to s.musicEqUserPresetsJson,
        "musicDspOutputProfilesJson" to s.musicDspOutputProfilesJson,
        "musicAutoOutputProfilesEnabled" to s.musicAutoOutputProfilesEnabled,
        "musicPerBtDeviceProfiles" to s.musicPerBtDeviceProfiles,
        "musicReplayGainMode" to s.musicReplayGainMode,
        "musicReplayGainPreventClipping" to s.musicReplayGainPreventClipping,
        "musicSoftLimiterEnabled" to s.musicSoftLimiterEnabled,
        "musicCrossfadeSeconds" to s.musicCrossfadeSeconds,
        "musicSmoothPauseResumeFade" to s.musicSmoothPauseResumeFade,
        "musicPlayerSkin" to s.musicPlayerSkin,
        "musicVisualizerStyle" to s.musicVisualizerStyle,
        "audiobookSmartRewindMode" to s.audiobookSmartRewindMode.name,
        "audiobookSleepTimerDefaultPreset" to s.audiobookSleepTimerDefaultPreset,
        "audiobookSleepFadeOutEnabled" to s.audiobookSleepFadeOutEnabled,
        "audiobookSleepChimeEnabled" to s.audiobookSleepChimeEnabled,
        "audiobookShakeToExtendEnabled" to s.audiobookShakeToExtendEnabled,
        "audiobookShakeSensitivity" to s.audiobookShakeSensitivity,
        "audiobookFaceDownPauseEnabled" to s.audiobookFaceDownPauseEnabled,
        "audiobookFaceDownAutoResumeEnabled" to s.audiobookFaceDownAutoResumeEnabled,
        "skipSilenceThresholdMode" to s.skipSilenceThresholdMode.name,
        "defaultSyncConflictPolicy" to s.defaultSyncConflictPolicy,
        "transferHistoryRetentionDays" to s.transferHistoryRetentionDays,
        "saveTransferConversionHistory" to s.saveTransferConversionHistory,
        "excludePrivateHiddenFromHistory" to s.excludePrivateHiddenFromHistory,
        "remoteAiReadTimeoutSec" to s.remoteAiReadTimeoutSec,
        "remoteAiTierPreference" to s.remoteAiTierPreference.name,
        "musicHeadsetDoubleAction" to s.musicHeadsetDoubleAction,
        "musicHeadsetTripleAction" to s.musicHeadsetTripleAction,
        "musicHeadsetLongAction" to s.musicHeadsetLongAction,
        "jellyfinRemoteMaxBitrateMbps" to s.jellyfinRemoteMaxBitrateMbps,
        "jellyfinRemoteMaxResolutionHeight" to s.jellyfinRemoteMaxResolutionHeight,
        "jellyfinOfflineCacheCapGb" to s.jellyfinOfflineCacheCapGb,
        "audiobookshelfOfflineCacheCapGb" to s.audiobookshelfOfflineCacheCapGb,
        "podcastAutoDownloadOnWifi" to s.podcastAutoDownloadOnWifi,
        "podcastAutoDownloadRequiresCharging" to s.podcastAutoDownloadRequiresCharging,
        "podcastPrunePlayedAfterHours" to s.podcastPrunePlayedAfterHours,
        "podcastRefreshIntervalHours" to s.podcastRefreshIntervalHours,
        "radioHeadsetPauseBehavior" to s.radioHeadsetPauseBehavior.name,
        "radioHideStationLogos" to s.radioHideStationLogos,
        "volumeBoosterBoostPercent" to s.volumeBoosterBoostPercent,
        "volumeBoosterMaxCapPercent" to s.volumeBoosterMaxCapPercent,
        "volumeBoosterCurve" to s.volumeBoosterCurve,
        "volumeBoosterExternalApps" to s.volumeBoosterExternalApps,
        "volumeBoosterAntiClipEnabled" to s.volumeBoosterAntiClipEnabled,
        "volumeBoosterAutoResetHeadset" to s.volumeBoosterAutoResetHeadset,
        "volumeBoosterPerOutputMemory" to s.volumeBoosterPerOutputMemory,
        "volumeBoosterSavedPerOutputJson" to s.volumeBoosterSavedPerOutputJson,
        "volumeBoosterSafetyAccepted" to s.volumeBoosterSafetyAccepted,
        "volumeBoosterHighCapAccepted" to s.volumeBoosterHighCapAccepted,
        "volumeBoosterLastNonZeroPercent" to s.volumeBoosterLastNonZeroPercent,
        "volumeBoosterLevelerMode" to s.volumeBoosterLevelerMode,
        "volumeBoosterLastActiveLevelerMode" to s.volumeBoosterLastActiveLevelerMode,
        "volumeBoosterLevelerStrengthPercent" to s.volumeBoosterLevelerStrengthPercent,
        "volumeBoosterVoiceClarityLift" to s.volumeBoosterVoiceClarityLift,
        "volumeBoosterAutoVideoLeveler" to s.volumeBoosterAutoVideoLeveler,
        "volumeBoosterExcludedPackages" to ImmichJson.arr(s.volumeBoosterExcludedPackages.sorted()),
        "showVideosInAndroidAuto" to s.showVideosInAndroidAuto,
        "autoVoiceFocusInCar" to s.autoVoiceFocusInCar,
        "includeUnlockedHiddenInAndroidAuto" to s.includeUnlockedHiddenInAndroidAuto,
        "pdfColorTheme" to s.pdfColorTheme,
        "comicReadingMode" to s.comicReadingMode,
        "comicTrimWhitespace" to s.comicTrimWhitespace,
        "epubTheme" to s.epubTheme,
        "epubFontFamily" to s.epubFontFamily,
        "epubFontSizeSp" to s.epubFontSizeSp,
        "epubLineHeightMultiplier" to s.epubLineHeightMultiplier.toDouble(),
        "epubMarginDp" to s.epubMarginDp,
        "eligibleFoldersOnlyScopes" to ImmichJson.arr(s.eligibleFoldersOnlyScopes.map { it.name }),
        "proCameraPresetsJson" to s.proCameraPresetsJson,
        "photoScanStickyDateIso" to s.photoScanStickyDateIso,
        "apkBackupMountId" to s.apkBackupMountId,
        "apkBackupFolderPath" to s.apkBackupFolderPath,
        "apkBackupFolderLabel" to s.apkBackupFolderLabel,
        "apkBackupFolderLayout" to s.apkBackupFolderLayout.name,
        "apkAutoBackupMode" to s.apkAutoBackupMode.name,
        "apkBackupVersionsToKeep" to s.apkBackupVersionsToKeep.name,
        "apkBackupIncludeObb" to s.apkBackupIncludeObb,
        "apkBackupIncludeExternalData" to s.apkBackupIncludeExternalData,
        "apkBackupIncludeRootData" to s.apkBackupIncludeRootData,
        "apkBackupRequireWifiForRemote" to s.apkBackupRequireWifiForRemote,
        "apkBackupStarredPackages" to ImmichJson.arr(s.apkBackupStarredPackages.sorted()),
        "permissionWatcherSilentAlertsEnabled" to s.permissionWatcherSilentAlertsEnabled,
        "keepassClipboardClearSeconds" to s.keepassClipboardClearSeconds,
        "keepassAutofillEnabled" to s.keepassAutofillEnabled,
        "keepassVaultBookmarksJson" to s.keepassVaultBookmarksJson,
        "notepadSavedMacrosJson" to s.notepadSavedMacrosJson,
        "notepadAutoTrimTrailingWhitespaceOnSave" to s.notepadAutoTrimTrailingWhitespaceOnSave,
        "notepadTabWidth" to s.notepadTabWidth,
    )

    fun decodeAppSettings(obj: ImmichJsonObject): AppSettings {
        val tagSets = buildMap<String, Set<FolderMediaTag>> {
            obj.obj("manualFolderTagSets")?.fields?.forEach { (k, el) ->
                val tags = (el as? ImmichJsonArray)?.strings()
                    ?.mapNotNull { runCatching { FolderMediaTag.valueOf(it) }.getOrNull() }
                    ?.toSet()
                    .orEmpty()
                if (tags.isNotEmpty()) put(k, tags)
            }
        }
        val subOrder = buildMap<String, List<String>> {
            obj.obj("drawerSubItemOrder")?.fields?.forEach { (k, el) ->
                val items = (el as? ImmichJsonArray)?.strings().orEmpty()
                if (items.isNotEmpty()) put(k, items)
            }
        }
        val safeBoosterCap = (obj.int("volumeBoosterMaxCapPercent") ?: 60).coerceIn(10, 100)
        return AppSettings(
            hasCompletedSetup = obj.boolean("hasCompletedSetup") ?: false,
            aiModelSelectionAuto = obj.boolean("aiModelSelectionAuto") ?: true,
            preferredAiModelsByCapability = decodeStringMap(obj.obj("preferredAiModelsByCapability")),
            allowMobileDataTransfers = obj.boolean("allowMobileDataTransfers") ?: true,
            autoTagNewPhotosWhenCharging = obj.boolean("autoTagNewPhotosWhenCharging") ?: false,
            idleScreenshotOcrIndexingEnabled = obj.boolean("idleScreenshotOcrIndexingEnabled") ?: false,
            autoStripGpsSerialsOnShare = obj.boolean("autoStripGpsSerialsOnShare") ?: false,
            allowByokCloudAi = obj.boolean("allowByokCloudAi") ?: false,
            hardBlockCloudAi = obj.boolean("hardBlockCloudAi") ?: false,
            showAllFeatures = obj.boolean("showAllFeatures") ?: true,
            hiddenFeatureIds = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.migrateHiddenFeatureIds(
                obj.array("hiddenFeatureIds")?.strings()?.toSet().orEmpty()
            ),
            defaultStartDestination = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.migrateStartDestination(
                obj.nonBlankString("defaultStartDestination")
                    ?: AppSettings.DEFAULT_START_DESTINATION
            ),
            appThemeMode = AppThemeMode.fromStored(obj.string("appThemeMode")),
            drawerSectionOrder = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.migrateDrawerSectionOrder(
                obj.array("drawerSectionOrder")?.strings().orEmpty()
            ),
            drawerSubItemOrder = subOrder,
            expandedDrawerGroupIds = obj.array("expandedDrawerGroupIds")?.strings()?.toSet()
                ?: AppSettings.DEFAULT_EXPANDED_DRAWER_GROUPS,
            galleryViewMode = enumOrDefault(obj.string("galleryViewMode"), GalleryViewMode.FOLDERS),
            showHiddenFolders = false,
            hiddenFoldersAutoHidePolicy = HiddenFoldersAutoHidePolicy.fromStored(
                obj.string("hiddenFoldersAutoHidePolicy")
            ),
            lanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.fromStored(
                obj.string("lanGalleryVisibilityPolicy")
            ),
            showUnlockedLanFolders = obj.boolean("showUnlockedLanFolders") ?: true,
            videoControlsAutoHideSeconds = (obj.int("videoControlsAutoHideSeconds")
                ?: AppSettings.DEFAULT_VIDEO_CONTROLS_AUTO_HIDE_SECONDS).coerceIn(0, 60),
            openedMediaBrightnessMode = com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode.fromStored(obj.string("openedMediaBrightnessMode")),
            openedMediaCustomBrightnessPercent = (obj.int("openedMediaCustomBrightnessPercent") ?: 100).coerceIn(5, 100),
            rememberedViewerBrightnessPercent = (obj.int("rememberedViewerBrightnessPercent") ?: -1)
                .let { if (it < 0) -1 else it.coerceIn(5, 100) },
            videoHorizontalDragSeekEnabled = obj.boolean("videoHorizontalDragSeekEnabled") ?: true,
            allowVolumeKeyBoostOver100 = obj.boolean("allowVolumeKeyBoostOver100") ?: false,
            requirePrivacyAuth = obj.boolean("requirePrivacyAuth") ?: false,
            filterMode = enumOrDefault(obj.string("filterMode"), FolderFilterMode.EXCLUDE_MODE),
            excludedBucketIds = obj.array("excludedBucketIds")?.strings()?.toSet().orEmpty(),
            includedBucketIds = obj.array("includedBucketIds")?.strings()?.toSet().orEmpty(),
            protectedBucketIds = obj.array("protectedBucketIds")?.strings()?.toSet().orEmpty(),
            pinnedBucketIds = obj.array("pinnedBucketIds")?.strings()?.toSet().orEmpty(),
            favoriteUris = obj.array("favoriteUris")?.strings()?.toSet().orEmpty(),
            customFolderCovers = decodeStringMap(obj.obj("customFolderCovers")),
            folderMediaTypeFilter = obj.nonBlankString("folderMediaTypeFilter")
                ?.let { runCatching { FolderMediaTag.valueOf(it) }.getOrNull() },
            groupFoldersByMediaType = obj.boolean("groupFoldersByMediaType") ?: false,
            collapseSystemAudioFolders = obj.boolean("collapseSystemAudioFolders") ?: true,
            collapseNestedFolderTrees = obj.boolean("collapseNestedFolderTrees") ?: false,
            subfolderGroupingMaxDepth = (obj.int("subfolderGroupingMaxDepth")
                ?: AppSettings.DEFAULT_SUBFOLDER_GROUPING_MAX_DEPTH)
                .coerceIn(AppSettings.MIN_SUBFOLDER_GROUPING_DEPTH, AppSettings.MAX_SUBFOLDER_GROUPING_DEPTH),
            folderDetailSubfolderLayout = com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout.fromStored(
                obj.string("folderDetailSubfolderLayout")
            ),
            userFolderGroups = obj.array("userFolderGroups")?.strings()?.toSet().orEmpty(),
            manualFolderTagSets = tagSets,
            manualFolderTags = tagSets.mapValues { FolderMediaClassifier.resolvePrimaryTag(it.value) },
            folderGridColumns = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.clampFolderColumns(
                obj.int("folderGridColumns") ?: com.danielsapps.suite1337.core.gallery.GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS
            ),
            mediaGridColumns = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.clampMediaColumns(
                obj.int("mediaGridColumns") ?: obj.int("gridColumns") ?: com.danielsapps.suite1337.core.gallery.GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS
            ),
            gridColumns = com.danielsapps.suite1337.core.gallery.GalleryGridSizing.clampMediaColumns(
                obj.int("mediaGridColumns") ?: obj.int("gridColumns") ?: com.danielsapps.suite1337.core.gallery.GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS
            ),
            thumbnailFitMode = enumOrDefault(
                obj.string("thumbnailFitMode"),
                com.danielsapps.suite1337.core.gallery.ThumbnailFitMode.SQUARED_CROP
            ),
            sortOption = enumOrDefault(obj.string("sortOption"), GallerySortOption.DATE_DESC),
            recycleBinEnabled = obj.boolean("recycleBinEnabled") ?: true,
            recycleBinRetentionDays = (obj.int("recycleBinRetentionDays") ?: 30).coerceIn(7, 30),
            customExportTreeUri = obj.nonBlankString("customExportTreeUri"),
            customExportDisplayName = obj.nonBlankString("customExportDisplayName"),
            exportFilenameTemplate = obj.nonBlankString("exportFilenameTemplate")
                ?: AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE,
            exportCollisionRule = enumOrDefault(obj.string("exportCollisionRule"), ExportCollisionRule.AUTO_INCREMENT),
            autoUploadExportsEnabled = obj.boolean("autoUploadExportsEnabled") ?: false,
            autoUploadTargetServiceId = obj.nonBlankString("autoUploadTargetServiceId"),
            autoUploadRemotePath = obj.string("autoUploadRemotePath").orEmpty(),
            defaultVideoCodec = enumOrDefault(obj.string("defaultVideoCodec"), VideoCodecOption.H264),
            defaultAudioCodec = enumOrDefault(obj.string("defaultAudioCodec"), AudioCodecOption.AAC),
            defaultImageFormat = enumOrDefault(obj.string("defaultImageFormat"), ImageOutputFormat.JPEG),
            strictSizeCapDefault = obj.boolean("strictSizeCapDefault") ?: false,
            saveSmartShareToGalleryDefault = obj.boolean("saveSmartShareToGalleryDefault") ?: false,
            enableCustomFfmpegConsole = obj.boolean("enableCustomFfmpegConsole") ?: false,
            defaultPlayerEngine = enumOrDefault(obj.string("defaultPlayerEngine"), PlayerEnginePreference.AUTO),
            autoPipEnabled = obj.boolean("autoPipEnabled") ?: true,
            backgroundAudioEnabled = obj.boolean("backgroundAudioEnabled") ?: true,
            midiSoundFontPath = obj.nonBlankString("midiSoundFontPath"),
            midiSoundFontDisplayName = obj.nonBlankString("midiSoundFontDisplayName"),
            scanExactDuplicatesDefault = obj.boolean("scanExactDuplicatesDefault") ?: true,
            scanSimilarPhotosDefault = obj.boolean("scanSimilarPhotosDefault") ?: true,
            scanCorruptFilesDefault = obj.boolean("scanCorruptFilesDefault") ?: true,
            deepCorruptDecodeDefault = obj.boolean("deepCorruptDecodeDefault") ?: false,
            defaultDuplicateStrategy = enumOrDefault(obj.string("defaultDuplicateStrategy"), DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY),
            explorerOpenTabsRaw = obj.string("explorerOpenTabsRaw").orEmpty(),
            explorerHomeTabsRaw = obj.string("explorerHomeTabsRaw").orEmpty(),
            explorerActiveTabIndex = (obj.int("explorerActiveTabIndex") ?: 0).coerceAtLeast(0),
            explorerBookmarksRaw = obj.string("explorerBookmarksRaw").orEmpty(),
            explorerSafMountsRaw = obj.string("explorerSafMountsRaw").orEmpty(),
            explorerViewMode = obj.nonBlankString("explorerViewMode") ?: "COMPACT_LIST",
            explorerSortField = obj.nonBlankString("explorerSortField") ?: "NATURAL_NUMERIC",
            explorerSortAscending = obj.boolean("explorerSortAscending") ?: true,
            explorerFoldersFirst = obj.boolean("explorerFoldersFirst") ?: true,
            explorerShowHiddenFiles = obj.boolean("explorerShowHiddenFiles") ?: false,
            explorerBackScrollBehavior = ExplorerBackScrollBehavior.fromStored(
                obj.string("explorerBackScrollBehavior")
            ),
            explorerRemoteThumbMode = obj.nonBlankString("explorerRemoteThumbMode") ?: "SHARED_PACK",
            explorerShowThumbnails = obj.boolean("explorerShowThumbnails") ?: true,
            thumbnailsRootFolderPath = obj.nonBlankString("thumbnailsRootFolderPath")
                ?: AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH,
            generateHashesWithThumbnails = obj.boolean("generateHashesWithThumbnails") ?: false,
            thumbHashScopeMode = com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode.fromStored(
                obj.string("thumbHashScopeMode")
            ),
            thumbHashFullReadThreshold = com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.fromStored(
                obj.string("thumbHashFullReadThreshold")
            ),
            defaultSyncUseHashVerification = obj.boolean("defaultSyncUseHashVerification") ?: true,
            defaultSyncIgnoreDuplicateHashFiles = obj.boolean("defaultSyncIgnoreDuplicateHashFiles") ?: true,
            defaultSameNameDifferentHashPolicy = obj.nonBlankString("defaultSameNameDifferentHashPolicy")
                ?: "ASK_ON_MANUAL_RENAME_BACKGROUND",
            explorerEnableShizuku = obj.boolean("explorerEnableShizuku") ?: false,
            explorerEnableRoot = obj.boolean("explorerEnableRoot") ?: false,
            cryptomatorBookmarksRaw = obj.string("cryptomatorBookmarksRaw").orEmpty(),
            renamePresetsRaw = obj.string("renamePresetsRaw").orEmpty(),
            externalAutomationEnabled = obj.boolean("externalAutomationEnabled") ?: false,
            automationAllowSyncPair = obj.boolean("automationAllowSyncPair") ?: true,
            automationAllowAiWorkflow = obj.boolean("automationAllowAiWorkflow") ?: true,
            automationAllowLocalServer = obj.boolean("automationAllowLocalServer") ?: true,
            lanServerScopedRootPath = obj.string("lanServerScopedRootPath").orEmpty(),
            lanServerEnableFtp = obj.boolean("lanServerEnableFtp") ?: true,
            lanServerFtpPort = (obj.int("lanServerFtpPort") ?: 2121).coerceIn(1024, 65535),
            lanServerRequireFtpsTls = obj.boolean("lanServerRequireFtpsTls") ?: false,
            lanServerEnableWebDav = obj.boolean("lanServerEnableWebDav") ?: true,
            lanServerWebDavPort = (obj.int("lanServerWebDavPort") ?: 8080).coerceIn(1024, 65535),
            lanServerEnableSmb = obj.boolean("lanServerEnableSmb") ?: true,
            lanServerSmbPort = (obj.int("lanServerSmbPort") ?: 4445).coerceIn(1024, 65535),
            lanServerSmbShareName = obj.nonBlankString("lanServerSmbShareName") ?: "Suite1337",
            lanServerReadOnly = obj.boolean("lanServerReadOnly") ?: true,
            lanServerRequireAuth = obj.boolean("lanServerRequireAuth") ?: true,
            lanServerAllowAnonymousRead = obj.boolean("lanServerAllowAnonymousRead") ?: false,
            lanServerIdleTimeoutMinutes = (obj.int("lanServerIdleTimeoutMinutes") ?: 15).coerceIn(0, 240),
            lanServerRootPortForwarding = obj.boolean("lanServerRootPortForwarding") ?: false,
            musicAllowedFolderBuckets = obj.array("musicAllowedFolderBuckets")?.strings()?.toSet().orEmpty(),
            musicHiddenArtists = obj.array("musicHiddenArtists")?.strings()?.toSet().orEmpty(),
            musicHiddenAlbums = obj.array("musicHiddenAlbums")?.strings()?.toSet().orEmpty(),
            musicSourceFilter = obj.nonBlankString("musicSourceFilter")
                ?: AppSettings.DEFAULT_MUSIC_SOURCE_FILTER,
            musicSurfaceGroupByGenre = obj.boolean("musicSurfaceGroupByGenre") ?: false,
            navidromeWifiStreamQuality = obj.nonBlankString("navidromeWifiStreamQuality")
                ?: AppSettings.DEFAULT_NAVIDROME_WIFI_QUALITY,
            navidromeRemoteStreamQuality = obj.nonBlankString("navidromeRemoteStreamQuality")
                ?: AppSettings.DEFAULT_NAVIDROME_REMOTE_QUALITY,
            streamReadAheadBufferSec = (obj.int("streamReadAheadBufferSec")
                ?: AppSettings.DEFAULT_STREAM_READ_AHEAD_BUFFER_SEC).coerceIn(5, 180),
            navidromeOfflineCacheCapGb = (obj.int("navidromeOfflineCacheCapGb")
                ?: AppSettings.DEFAULT_NAVIDROME_CACHE_CAP_GB).coerceIn(1, 100),
            musicEqUserPresetsJson = obj.nonBlankString("musicEqUserPresetsJson") ?: "[]",
            musicDspOutputProfilesJson = obj.nonBlankString("musicDspOutputProfilesJson") ?: "{}",
            musicAutoOutputProfilesEnabled = obj.boolean("musicAutoOutputProfilesEnabled") ?: false,
            musicPerBtDeviceProfiles = obj.boolean("musicPerBtDeviceProfiles") ?: true,
            musicReplayGainMode = obj.nonBlankString("musicReplayGainMode") ?: "OFF",
            musicReplayGainPreventClipping = obj.boolean("musicReplayGainPreventClipping") ?: true,
            musicSoftLimiterEnabled = obj.boolean("musicSoftLimiterEnabled") ?: true,
            musicCrossfadeSeconds = (obj.int("musicCrossfadeSeconds") ?: 0).coerceIn(0, 12),
            musicSmoothPauseResumeFade = obj.boolean("musicSmoothPauseResumeFade") ?: false,
            musicPlayerSkin = obj.nonBlankString("musicPlayerSkin") ?: "DYNAMIC_COVER_MATERIAL_YOU",
            musicVisualizerStyle = obj.nonBlankString("musicVisualizerStyle") ?: "ALBUM_ART",
            audiobookSmartRewindMode = AudiobookSmartRewindMode.fromStored(
                obj.string("audiobookSmartRewindMode")
            ),
            audiobookSleepTimerDefaultPreset = obj.nonBlankString("audiobookSleepTimerDefaultPreset") ?: "MIN_30",
            audiobookSleepFadeOutEnabled = obj.boolean("audiobookSleepFadeOutEnabled") ?: true,
            audiobookSleepChimeEnabled = obj.boolean("audiobookSleepChimeEnabled") ?: true,
            audiobookShakeToExtendEnabled = obj.boolean("audiobookShakeToExtendEnabled") ?: false,
            audiobookShakeSensitivity = obj.nonBlankString("audiobookShakeSensitivity") ?: "MEDIUM",
            audiobookFaceDownPauseEnabled = obj.boolean("audiobookFaceDownPauseEnabled") ?: false,
            audiobookFaceDownAutoResumeEnabled = obj.boolean("audiobookFaceDownAutoResumeEnabled") ?: true,
            skipSilenceThresholdMode = SkipSilenceThresholdMode.fromStored(
                obj.string("skipSilenceThresholdMode")
            ),
            defaultSyncConflictPolicy = obj.nonBlankString("defaultSyncConflictPolicy") ?: "KEEP_BOTH",
            transferHistoryRetentionDays = (obj.int("transferHistoryRetentionDays")
                ?: AppSettings.DEFAULT_TRANSFER_HISTORY_RETENTION_DAYS).coerceIn(0, 365),
            saveTransferConversionHistory = obj.boolean("saveTransferConversionHistory") ?: true,
            excludePrivateHiddenFromHistory = obj.boolean("excludePrivateHiddenFromHistory") ?: true,
            remoteAiReadTimeoutSec = (obj.int("remoteAiReadTimeoutSec")
                ?: AppSettings.DEFAULT_REMOTE_AI_READ_TIMEOUT_SEC).coerceIn(0, 3600),
            remoteAiTierPreference = RemoteAiTierPreference.fromStored(
                obj.string("remoteAiTierPreference")
            ),
            musicHeadsetDoubleAction = obj.nonBlankString("musicHeadsetDoubleAction") ?: "NEXT_TRACK",
            musicHeadsetTripleAction = obj.nonBlankString("musicHeadsetTripleAction") ?: "PREVIOUS_TRACK",
            musicHeadsetLongAction = obj.nonBlankString("musicHeadsetLongAction") ?: "TOGGLE_FAVORITE",
            jellyfinRemoteMaxBitrateMbps = (obj.int("jellyfinRemoteMaxBitrateMbps")
                ?: AppSettings.DEFAULT_JELLYFIN_REMOTE_MAX_BITRATE_MBPS).coerceIn(1, 120),
            jellyfinRemoteMaxResolutionHeight = (obj.int("jellyfinRemoteMaxResolutionHeight")
                ?: AppSettings.DEFAULT_JELLYFIN_REMOTE_MAX_RES_HEIGHT).coerceIn(360, 2160),
            jellyfinOfflineCacheCapGb = (obj.int("jellyfinOfflineCacheCapGb")
                ?: AppSettings.DEFAULT_JELLYFIN_CACHE_CAP_GB).coerceIn(1, 200),
            audiobookshelfOfflineCacheCapGb = (obj.int("audiobookshelfOfflineCacheCapGb")
                ?: AppSettings.DEFAULT_AUDIOBOOKSHELF_CACHE_CAP_GB).coerceIn(1, 200),
            podcastAutoDownloadOnWifi = obj.boolean("podcastAutoDownloadOnWifi") ?: false,
            podcastAutoDownloadRequiresCharging = obj.boolean("podcastAutoDownloadRequiresCharging") ?: false,
            podcastPrunePlayedAfterHours = obj.int("podcastPrunePlayedAfterHours") ?: AppSettings.DEFAULT_PODCAST_PRUNE_HOURS,
            podcastRefreshIntervalHours = (obj.int("podcastRefreshIntervalHours") ?: AppSettings.DEFAULT_PODCAST_REFRESH_HOURS).coerceIn(0, 24),
            radioHeadsetPauseBehavior = RadioHeadsetPauseBehavior.fromStored(obj.string("radioHeadsetPauseBehavior")),
            radioHideStationLogos = obj.boolean("radioHideStationLogos") ?: false,
            volumeBoosterBoostPercent = (obj.int("volumeBoosterBoostPercent") ?: 0).coerceIn(0, safeBoosterCap),
            volumeBoosterMaxCapPercent = safeBoosterCap,
            volumeBoosterCurve = obj.nonBlankString("volumeBoosterCurve") ?: "LINEAR_DB",
            volumeBoosterExternalApps = obj.boolean("volumeBoosterExternalApps") ?: false,
            volumeBoosterAntiClipEnabled = obj.boolean("volumeBoosterAntiClipEnabled") ?: true,
            volumeBoosterAutoResetHeadset = obj.boolean("volumeBoosterAutoResetHeadset") ?: true,
            volumeBoosterPerOutputMemory = obj.boolean("volumeBoosterPerOutputMemory") ?: false,
            volumeBoosterSavedPerOutputJson = obj.nonBlankString("volumeBoosterSavedPerOutputJson") ?: "{}",
            volumeBoosterSafetyAccepted = obj.boolean("volumeBoosterSafetyAccepted") ?: false,
            volumeBoosterHighCapAccepted = obj.boolean("volumeBoosterHighCapAccepted") ?: false,
            volumeBoosterLastNonZeroPercent = (obj.int("volumeBoosterLastNonZeroPercent") ?: 25).coerceIn(1, safeBoosterCap),
            volumeBoosterLevelerMode = obj.nonBlankString("volumeBoosterLevelerMode") ?: "OFF",
            volumeBoosterLastActiveLevelerMode = obj.nonBlankString("volumeBoosterLastActiveLevelerMode") ?: "MOVIE_NIGHT",
            volumeBoosterLevelerStrengthPercent = (obj.int("volumeBoosterLevelerStrengthPercent") ?: 70).coerceIn(25, 100),
            volumeBoosterVoiceClarityLift = obj.boolean("volumeBoosterVoiceClarityLift") ?: true,
            volumeBoosterAutoVideoLeveler = obj.boolean("volumeBoosterAutoVideoLeveler") ?: false,
            volumeBoosterExcludedPackages = obj.array("volumeBoosterExcludedPackages")?.strings()
                ?.mapNotNull { it.trim().lowercase(java.util.Locale.US).takeIf { p -> p.isNotEmpty() } }
                ?.toSet()
                .orEmpty(),
            showVideosInAndroidAuto = obj.boolean("showVideosInAndroidAuto") ?: true,
            autoVoiceFocusInCar = obj.boolean("autoVoiceFocusInCar") ?: false,
            includeUnlockedHiddenInAndroidAuto = obj.boolean("includeUnlockedHiddenInAndroidAuto") ?: false,
            pdfColorTheme = obj.nonBlankString("pdfColorTheme") ?: AppSettings.DEFAULT_PDF_COLOR_THEME,
            comicReadingMode = obj.nonBlankString("comicReadingMode") ?: AppSettings.DEFAULT_COMIC_READING_MODE,
            comicTrimWhitespace = obj.boolean("comicTrimWhitespace") ?: false,
            epubTheme = obj.nonBlankString("epubTheme") ?: AppSettings.DEFAULT_EPUB_THEME,
            epubFontFamily = obj.nonBlankString("epubFontFamily") ?: AppSettings.DEFAULT_EPUB_FONT_FAMILY,
            epubFontSizeSp = (obj.int("epubFontSizeSp") ?: AppSettings.DEFAULT_EPUB_FONT_SIZE_SP).coerceIn(12, 32),
            epubLineHeightMultiplier = (obj.double("epubLineHeightMultiplier")?.toFloat()
                ?: AppSettings.DEFAULT_EPUB_LINE_HEIGHT_MULT).coerceIn(1.15f, 2.2f),
            epubMarginDp = (obj.int("epubMarginDp") ?: AppSettings.DEFAULT_EPUB_MARGIN_DP).coerceIn(8, 48),
            eligibleFoldersOnlyScopes = obj.array("eligibleFoldersOnlyScopes")?.strings()
                ?.mapNotNull { FolderVisibilityScope.fromStored(it) }
                ?.toSet()
                .orEmpty(),
            proCameraPresetsJson = obj.nonBlankString("proCameraPresetsJson") ?: "{}",
            photoScanStickyDateIso = obj.string("photoScanStickyDateIso").orEmpty().trim(),
            apkBackupMountId = obj.nonBlankString("apkBackupMountId")
                ?: com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID,
            apkBackupFolderPath = obj.nonBlankString("apkBackupFolderPath")
                ?: com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH,
            apkBackupFolderLabel = obj.string("apkBackupFolderLabel").orEmpty().trim(),
            apkBackupFolderLayout = com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout.fromStored(
                obj.string("apkBackupFolderLayout")
            ),
            apkAutoBackupMode = com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode.fromStored(
                obj.string("apkAutoBackupMode")
            ),
            apkBackupVersionsToKeep = com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep.fromStored(
                obj.string("apkBackupVersionsToKeep")
            ),
            apkBackupIncludeObb = obj.boolean("apkBackupIncludeObb") ?: false,
            apkBackupIncludeExternalData = obj.boolean("apkBackupIncludeExternalData") ?: false,
            apkBackupIncludeRootData = obj.boolean("apkBackupIncludeRootData") ?: false,
            apkBackupRequireWifiForRemote = obj.boolean("apkBackupRequireWifiForRemote") ?: true,
            apkBackupStarredPackages = obj.array("apkBackupStarredPackages")?.strings()
                ?.mapNotNull { it.trim().lowercase(java.util.Locale.US).takeIf { p -> p.isNotEmpty() } }
                ?.toSet()
                .orEmpty(),
            permissionWatcherSilentAlertsEnabled = obj.boolean("permissionWatcherSilentAlertsEnabled") ?: false,
            keepassClipboardClearSeconds = com.danielsapps.suite1337.core.settings.AppSettingsSecurityCodec
                .normalizeClipboardClearSeconds(obj.int("keepassClipboardClearSeconds")),
            keepassAutofillEnabled = obj.boolean("keepassAutofillEnabled") ?: false,
            keepassVaultBookmarksJson = obj.nonBlankString("keepassVaultBookmarksJson") ?: "[]",
            notepadSavedMacrosJson = obj.nonBlankString("notepadSavedMacrosJson") ?: "[]",
            notepadAutoTrimTrailingWhitespaceOnSave = obj.boolean("notepadAutoTrimTrailingWhitespaceOnSave") ?: false,
            notepadTabWidth = com.danielsapps.suite1337.core.settings.AppSettingsNotepadCodec
                .normalizeTabWidth(obj.int("notepadTabWidth")),
        )
    }

    private fun encodeStringMap(map: Map<String, String>): ImmichJsonObject =
        ImmichJson.obj(*map.entries.map { (k, v) -> k to v }.toTypedArray())

    private fun decodeStringMap(obj: ImmichJsonObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        return buildMap {
            for ((k, v) in obj.fields) {
                (v as? ImmichJsonPrimitive)?.asString?.let { put(k, it) }
            }
        }
    }

    private inline fun <reified E : Enum<E>> enumOrDefault(raw: String?, fallback: E): E =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
