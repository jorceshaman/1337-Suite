package com.danielsapps.suite1337.core.settings

import android.content.Context
import android.net.Uri
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.danielsapps.suite1337.core.explorer.ExplorerStateCodec
import com.danielsapps.suite1337.core.gallery.FolderFilterMode
import com.danielsapps.suite1337.core.gallery.FolderMediaClassifier
import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.core.gallery.FolderRollup
import com.danielsapps.suite1337.core.gallery.FolderTagOverrideStore
import com.danielsapps.suite1337.core.gallery.FolderVisibilityScope
import com.danielsapps.suite1337.core.gallery.GalleryGridSizing
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.GalleryViewMode
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.gallery.UserFolderGroup
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.data.local.FavoriteMediaDao
import com.danielsapps.suite1337.data.local.FavoriteMediaEntity
import com.danielsapps.suite1337.data.local.FolderTagDao
import com.danielsapps.suite1337.data.local.FolderTagOverrideEntity
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun AppSettingsPreferences.applyBackupSnapshotImpl(restored: AppSettings, mergeCollections: Boolean) {
        val current = awaitLoadedSettings()
        val effectivePreferredAi = if (mergeCollections) {
            current.preferredAiModelsByCapability + restored.preferredAiModelsByCapability
        } else {
            restored.preferredAiModelsByCapability
        }
        val effectiveSubOrder = if (mergeCollections) {
            current.drawerSubItemOrder + restored.drawerSubItemOrder
        } else {
            restored.drawerSubItemOrder
        }
        val effectiveExpandedGroups = if (mergeCollections) {
            current.expandedDrawerGroupIds + restored.expandedDrawerGroupIds
        } else {
            restored.expandedDrawerGroupIds
        }
        val effectiveExcluded = if (mergeCollections) {
            current.excludedBucketIds + restored.excludedBucketIds
        } else {
            restored.excludedBucketIds
        }
        val effectiveIncluded = if (mergeCollections) {
            current.includedBucketIds + restored.includedBucketIds
        } else {
            restored.includedBucketIds
        }
        val effectiveProtected = if (mergeCollections) {
            current.protectedBucketIds + restored.protectedBucketIds
        } else {
            restored.protectedBucketIds
        }
        val effectivePinned = if (mergeCollections) {
            current.pinnedBucketIds + restored.pinnedBucketIds
        } else {
            restored.pinnedBucketIds
        }
        val effectiveFavorites = if (mergeCollections) {
            current.favoriteUris + restored.favoriteUris
        } else {
            restored.favoriteUris
        }
        val effectiveCovers = if (mergeCollections) {
            current.customFolderCovers + restored.customFolderCovers
        } else {
            restored.customFolderCovers
        }
        val effectiveTagSets = if (mergeCollections) {
            current.manualFolderTagSets + restored.manualFolderTagSets
        } else {
            restored.manualFolderTagSets
        }
        val effectiveBookmarksRaw = if (mergeCollections) {
            val curBms = ExplorerStateCodec.parseBookmarks(current.explorerBookmarksRaw)
            val newBms = ExplorerStateCodec.parseBookmarks(restored.explorerBookmarksRaw)
            val mergedBms = curBms.filterNot { ex ->
                newBms.any { it.id == ex.id || (it.mountId == ex.mountId && it.path == ex.path) }
            } + newBms
            ExplorerStateCodec.serializeBookmarks(mergedBms)
        } else {
            restored.explorerBookmarksRaw
        }
        val effectiveHiddenFeatures = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.migrateHiddenFeatureIds(
            AppSettingsPrefsCodec.resolveRestoredHiddenFeatures(
                restoredHidden = restored.hiddenFeatureIds,
                restoredShowAllFeatures = restored.showAllFeatures
            )
        )
        val effectiveDrawerOrder = com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.migrateDrawerSectionOrder(
            if (mergeCollections && restored.drawerSectionOrder.isEmpty()) {
                current.drawerSectionOrder
            } else {
                restored.drawerSectionOrder
            }
        )
        val effectiveMusicAllowedFolders = if (mergeCollections) {
            current.musicAllowedFolderBuckets + restored.musicAllowedFolderBuckets
        } else {
            restored.musicAllowedFolderBuckets
        }
        val effectiveMusicHiddenArtists = if (mergeCollections) {
            current.musicHiddenArtists + restored.musicHiddenArtists
        } else {
            restored.musicHiddenArtists
        }
        val effectiveMusicHiddenAlbums = if (mergeCollections) {
            current.musicHiddenAlbums + restored.musicHiddenAlbums
        } else {
            restored.musicHiddenAlbums
        }
        val effectiveCryptomatorBookmarks = if (mergeCollections) {
            AppSettingsPrefsCodec.mergeDelimitedByFirstField(current.cryptomatorBookmarksRaw, restored.cryptomatorBookmarksRaw)
        } else {
            restored.cryptomatorBookmarksRaw
        }
        val effectiveRenamePresets = if (mergeCollections) {
            AppSettingsPrefsCodec.mergeDelimitedByFirstField(current.renamePresetsRaw, restored.renamePresetsRaw)
        } else {
            restored.renamePresetsRaw
        }

        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyHasCompletedSetup] = restored.hasCompletedSetup
            prefs[AppSettingsKeys.keyHasCompletedAppCacheThumbPurgeV1] = restored.hasCompletedAppCacheThumbPurgeV1
            prefs[AppSettingsKeys.keyAiModelSelectionAuto] = restored.aiModelSelectionAuto
            prefs[AppSettingsKeys.keyPreferredAiModels] = AppSettingsPrefsCodec.serializeKeyValueMap(effectivePreferredAi)
            prefs[AppSettingsKeys.keyAllowMobileDataTransfers] = restored.allowMobileDataTransfers
            prefs[AppSettingsKeys.keyAutoTagNewPhotosWhenCharging] = restored.autoTagNewPhotosWhenCharging
            prefs[AppSettingsKeys.keyAllowByokCloudAi] = restored.allowByokCloudAi
            prefs[AppSettingsKeys.keyHardBlockCloudAi] = restored.hardBlockCloudAi
            prefs[AppSettingsKeys.keyShowAllFeatures] = restored.showAllFeatures
            prefs[AppSettingsKeys.keyHiddenFeatures] = effectiveHiddenFeatures
            prefs[AppSettingsKeys.keyDefaultStartDestination] =
                com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry.migrateStartDestination(restored.defaultStartDestination)
            prefs[AppSettingsKeys.keyAppThemeMode] = restored.appThemeMode.name
            prefs[AppSettingsKeys.keyDrawerSectionOrder] = AppSettingsPrefsCodec.serializeOrderedList(effectiveDrawerOrder)
            prefs[AppSettingsKeys.keyDrawerSubItemOrder] = AppSettingsPrefsCodec.serializeSubItemOrders(effectiveSubOrder)
            prefs[AppSettingsKeys.keyExpandedDrawerGroups] = effectiveExpandedGroups
            prefs[AppSettingsKeys.keyViewMode] = restored.galleryViewMode.name
            prefs.remove(AppSettingsKeys.keyShowHidden)
            prefs[AppSettingsKeys.keyHiddenFoldersAutoHidePolicy] = restored.hiddenFoldersAutoHidePolicy.name
            prefs[AppSettingsKeys.keyLanGalleryVisibilityPolicy] = restored.lanGalleryVisibilityPolicy.name
            prefs[AppSettingsKeys.keyShowUnlockedLanFolders] = restored.showUnlockedLanFolders
            prefs[AppSettingsKeys.keyVideoControlsAutoHideSeconds] = restored.videoControlsAutoHideSeconds.coerceIn(0, 60)
            prefs[AppSettingsKeys.keyOpenedMediaBrightnessMode] = restored.openedMediaBrightnessMode.name
            prefs[AppSettingsKeys.keyOpenedMediaCustomBrightnessPercent] = restored.openedMediaCustomBrightnessPercent.coerceIn(5, 100)
            prefs[AppSettingsKeys.keyRememberedViewerBrightnessPercent] =
                if (restored.rememberedViewerBrightnessPercent < 0) -1 else restored.rememberedViewerBrightnessPercent.coerceIn(5, 100)
            prefs[AppSettingsKeys.keyVideoHorizontalDragSeekEnabled] = restored.videoHorizontalDragSeekEnabled
            prefs[AppSettingsKeys.keyAllowVolumeKeyBoostOver100] = restored.allowVolumeKeyBoostOver100
            if (restored.hiddenFoldersAutoHidePolicy != HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY) {
                prefs[AppSettingsKeys.keyPersistedShowHidden] = false
            }
            _sessionShowHiddenFolders.value = false
            prefs[AppSettingsKeys.keyRequirePrivacyAuth] = restored.requirePrivacyAuth
            prefs[AppSettingsKeys.keyFilterMode] = restored.filterMode.name
            prefs[AppSettingsKeys.keyExcludedBuckets] = effectiveExcluded
            prefs[AppSettingsKeys.keyIncludedBuckets] = effectiveIncluded
            prefs[AppSettingsKeys.keyProtectedBuckets] = effectiveProtected
            prefs[AppSettingsKeys.keyPinnedBuckets] = effectivePinned
            if (resolveFavoriteMediaDao() != null) {
                prefs.remove(AppSettingsKeys.keyFavoriteUris)
            } else {
                prefs[AppSettingsKeys.keyFavoriteUris] = effectiveFavorites
            }
            prefs[AppSettingsKeys.keyCustomFolderCovers] = AppSettingsPrefsCodec.serializeKeyValueMap(effectiveCovers)
            val typeFilter = restored.folderMediaTypeFilter
            if (typeFilter != null) prefs[AppSettingsKeys.keyFolderMediaTypeFilter] = typeFilter.name else prefs.remove(AppSettingsKeys.keyFolderMediaTypeFilter)
            prefs[AppSettingsKeys.keyGroupFoldersByMediaType] = restored.groupFoldersByMediaType
            prefs[AppSettingsKeys.keyCollapseSystemAudioFolders] = restored.collapseSystemAudioFolders
            prefs[AppSettingsKeys.keyCollapseNestedFolderTrees] = restored.collapseNestedFolderTrees
            prefs[AppSettingsKeys.keySubfolderGroupingMaxDepth] = restored.subfolderGroupingMaxDepth
                .coerceIn(AppSettings.MIN_SUBFOLDER_GROUPING_DEPTH, AppSettings.MAX_SUBFOLDER_GROUPING_DEPTH)
            prefs[AppSettingsKeys.keyFolderDetailSubfolderLayout] = restored.folderDetailSubfolderLayout.name
            prefs[AppSettingsKeys.keyUserFolderGroups] = restored.userFolderGroups
            prefs[AppSettingsKeys.keyManualFolderTags] = AppSettingsPrefsCodec.serializeManualFolderTagSets(effectiveTagSets)
            val clampedFolderCols = GalleryGridSizing.clampFolderColumns(restored.folderGridColumns)
            val clampedMediaCols = GalleryGridSizing.clampMediaColumns(restored.mediaGridColumns)
            prefs[AppSettingsKeys.keyFolderGridColumns] = clampedFolderCols
            prefs[AppSettingsKeys.keyMediaGridColumns] = clampedMediaCols
            prefs[AppSettingsKeys.keyGridColumns] = clampedMediaCols
            prefs[AppSettingsKeys.keyThumbnailFitMode] = restored.thumbnailFitMode.name
            prefs[AppSettingsKeys.keySortOption] = restored.sortOption.name
            prefs[AppSettingsKeys.keyRecycleBinEnabled] = restored.recycleBinEnabled
            prefs[AppSettingsKeys.keyRecycleBinRetentionDays] = restored.recycleBinRetentionDays.coerceIn(7, 30)
            if (!restored.customExportTreeUri.isNullOrBlank()) prefs[AppSettingsKeys.keyCustomExportTreeUri] = restored.customExportTreeUri else prefs.remove(AppSettingsKeys.keyCustomExportTreeUri)
            if (!restored.customExportDisplayName.isNullOrBlank()) prefs[AppSettingsKeys.keyCustomExportDisplayName] = restored.customExportDisplayName else prefs.remove(AppSettingsKeys.keyCustomExportDisplayName)
            prefs[AppSettingsKeys.keyExportFilenameTemplate] = restored.exportFilenameTemplate
            prefs[AppSettingsKeys.keyExportCollisionRule] = restored.exportCollisionRule.name
            prefs[AppSettingsKeys.keyAutoUploadExportsEnabled] = restored.autoUploadExportsEnabled
            if (!restored.autoUploadTargetServiceId.isNullOrBlank()) prefs[AppSettingsKeys.keyAutoUploadTargetServiceId] = restored.autoUploadTargetServiceId else prefs.remove(AppSettingsKeys.keyAutoUploadTargetServiceId)
            prefs[AppSettingsKeys.keyAutoUploadRemotePath] = restored.autoUploadRemotePath
            prefs[AppSettingsKeys.keyDefaultVideoCodec] = restored.defaultVideoCodec.name
            prefs[AppSettingsKeys.keyDefaultAudioCodec] = restored.defaultAudioCodec.name
            prefs[AppSettingsKeys.keyDefaultImageFormat] = restored.defaultImageFormat.name
            prefs[AppSettingsKeys.keyStrictSizeCapDefault] = restored.strictSizeCapDefault
            prefs[AppSettingsKeys.keySaveSmartShareToGallery] = restored.saveSmartShareToGalleryDefault
            prefs[AppSettingsKeys.keyEnableCustomFfmpegConsole] = restored.enableCustomFfmpegConsole
            prefs[AppSettingsKeys.keyDefaultPlayerEngine] = restored.defaultPlayerEngine.name
            prefs[AppSettingsKeys.keyAutoPipEnabled] = restored.autoPipEnabled
            prefs[AppSettingsKeys.keyBackgroundAudioEnabled] = restored.backgroundAudioEnabled
            if (!restored.midiSoundFontPath.isNullOrBlank()) prefs[AppSettingsKeys.keyMidiSoundFontPath] = restored.midiSoundFontPath else prefs.remove(AppSettingsKeys.keyMidiSoundFontPath)
            if (!restored.midiSoundFontDisplayName.isNullOrBlank()) prefs[AppSettingsKeys.keyMidiSoundFontDisplayName] = restored.midiSoundFontDisplayName else prefs.remove(AppSettingsKeys.keyMidiSoundFontDisplayName)
            prefs[AppSettingsKeys.keyScanExactDuplicates] = restored.scanExactDuplicatesDefault
            prefs[AppSettingsKeys.keyScanSimilarPhotos] = restored.scanSimilarPhotosDefault
            prefs[AppSettingsKeys.keyScanCorruptFiles] = restored.scanCorruptFilesDefault
            prefs[AppSettingsKeys.keyDeepCorruptDecode] = restored.deepCorruptDecodeDefault
            prefs[AppSettingsKeys.keyDefaultDuplicateStrategy] = restored.defaultDuplicateStrategy.name
            prefs[AppSettingsKeys.keyExplorerOpenTabsRaw] = restored.explorerOpenTabsRaw
            prefs[AppSettingsKeys.keyExplorerHomeTabsRaw] = restored.explorerHomeTabsRaw
            prefs[AppSettingsKeys.keyExplorerActiveTabIndex] = restored.explorerActiveTabIndex.coerceAtLeast(0)
            prefs[AppSettingsKeys.keyExplorerBookmarksRaw] = effectiveBookmarksRaw
            prefs[AppSettingsKeys.keyExplorerSafMountsRaw] = restored.explorerSafMountsRaw
            prefs[AppSettingsKeys.keyExplorerViewMode] = restored.explorerViewMode
            prefs[AppSettingsKeys.keyExplorerSortField] = restored.explorerSortField
            prefs[AppSettingsKeys.keyExplorerSortAscending] = restored.explorerSortAscending
            prefs[AppSettingsKeys.keyExplorerFoldersFirst] = restored.explorerFoldersFirst
            prefs[AppSettingsKeys.keyExplorerShowHiddenFiles] = restored.explorerShowHiddenFiles
            prefs[AppSettingsKeys.keyExplorerBackScrollBehavior] = restored.explorerBackScrollBehavior.name
            prefs[AppSettingsKeys.keyExplorerShowThumbnails] = restored.explorerShowThumbnails
            prefs[AppSettingsKeys.keyExplorerRemoteThumbMode] = restored.explorerRemoteThumbMode
            prefs[AppSettingsKeys.keyThumbnailsRootFolderPath] =
                restored.thumbnailsRootFolderPath.ifBlank { AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH }
            prefs[AppSettingsKeys.keyGenerateHashesWithThumbnails] = restored.generateHashesWithThumbnails
            prefs[AppSettingsKeys.keyThumbHashScopeMode] = restored.thumbHashScopeMode.name
            prefs[AppSettingsKeys.keyThumbHashFullReadThreshold] = restored.thumbHashFullReadThreshold.name
            prefs[AppSettingsKeys.keyDefaultSyncUseHashVerification] = restored.defaultSyncUseHashVerification
            prefs[AppSettingsKeys.keyDefaultSyncIgnoreDuplicateHashFiles] = restored.defaultSyncIgnoreDuplicateHashFiles
            prefs[AppSettingsKeys.keyDefaultSameNameDifferentHashPolicy] =
                restored.defaultSameNameDifferentHashPolicy.ifBlank { "ASK_ON_MANUAL_RENAME_BACKGROUND" }
            prefs[AppSettingsKeys.keyExplorerEnableShizuku] = restored.explorerEnableShizuku
            prefs[AppSettingsKeys.keyExplorerEnableRoot] = restored.explorerEnableRoot
            prefs[AppSettingsKeys.keyCryptomatorBookmarksRaw] = effectiveCryptomatorBookmarks
            prefs[AppSettingsKeys.keyRenamePresetsRaw] = effectiveRenamePresets
            prefs[AppSettingsKeys.keyExternalAutomationEnabled] = restored.externalAutomationEnabled
            prefs[AppSettingsKeys.keyAutomationAllowSyncPair] = restored.automationAllowSyncPair
            prefs[AppSettingsKeys.keyAutomationAllowAiWorkflow] = restored.automationAllowAiWorkflow
            prefs[AppSettingsKeys.keyAutomationAllowLocalServer] = restored.automationAllowLocalServer
            prefs[AppSettingsKeys.keyMusicEqUserPresetsJson] = restored.musicEqUserPresetsJson.ifBlank { "[]" }
            prefs[AppSettingsKeys.keyMusicDspOutputProfilesJson] = restored.musicDspOutputProfilesJson.ifBlank { "{}" }
            prefs[AppSettingsKeys.keyMusicAutoOutputProfiles] = restored.musicAutoOutputProfilesEnabled
            prefs[AppSettingsKeys.keyMusicPerBtDeviceProfiles] = restored.musicPerBtDeviceProfiles
            prefs[AppSettingsKeys.keyMusicReplayGainMode] = restored.musicReplayGainMode.ifBlank { "OFF" }
            prefs[AppSettingsKeys.keyMusicReplayGainPreventClip] = restored.musicReplayGainPreventClipping
            prefs[AppSettingsKeys.keyMusicSoftLimiter] = restored.musicSoftLimiterEnabled
            prefs[AppSettingsKeys.keyMusicPeqEnabled] = restored.musicPeqEnabled
            prefs[AppSettingsKeys.keyMusicPeqBandsJson] = restored.musicPeqBandsJson.ifBlank { "[]" }
            prefs[AppSettingsKeys.keyMusicPeqPreampDb] = restored.musicPeqPreampDb.coerceIn(-24f, 24f).toString()
            prefs[AppSettingsKeys.keyMusicBs2bPreset] = restored.musicBs2bPreset.ifBlank { "OFF" }
            prefs[AppSettingsKeys.keyMusicBs2bCutoffHz] = restored.musicBs2bCutoffHz.coerceIn(300, 2000)
            prefs[AppSettingsKeys.keyMusicBs2bFeedDb] = restored.musicBs2bFeedDb.coerceIn(1f, 15f).toString()
            prefs[AppSettingsKeys.keyBitPerfectUsbDac] = restored.bitPerfectUsbDacEnabled
            prefs[AppSettingsKeys.keyMusicCrossfadeSeconds] = restored.musicCrossfadeSeconds.coerceIn(0, 12)
            prefs[AppSettingsKeys.keyMusicSmoothFade] = restored.musicSmoothPauseResumeFade
            prefs[AppSettingsKeys.keyMusicPlayerSkin] = restored.musicPlayerSkin.ifBlank { "DYNAMIC_COVER_MATERIAL_YOU" }
            prefs[AppSettingsKeys.keyMusicVisualizerStyle] = restored.musicVisualizerStyle.ifBlank { "ALBUM_ART" }
            prefs[AppSettingsKeys.keyAudiobookSmartRewindMode] = restored.audiobookSmartRewindMode.name
            prefs[AppSettingsKeys.keyAudiobookSleepTimerDefaultPreset] = restored.audiobookSleepTimerDefaultPreset
            prefs[AppSettingsKeys.keyAudiobookSleepFadeOutEnabled] = restored.audiobookSleepFadeOutEnabled
            prefs[AppSettingsKeys.keyAudiobookSleepChimeEnabled] = restored.audiobookSleepChimeEnabled
            prefs[AppSettingsKeys.keyAudiobookShakeToExtendEnabled] = restored.audiobookShakeToExtendEnabled
            prefs[AppSettingsKeys.keyAudiobookShakeSensitivity] = restored.audiobookShakeSensitivity
            prefs[AppSettingsKeys.keyAudiobookFaceDownPauseEnabled] = restored.audiobookFaceDownPauseEnabled
            prefs[AppSettingsKeys.keyAudiobookFaceDownAutoResumeEnabled] = restored.audiobookFaceDownAutoResumeEnabled
            prefs[AppSettingsKeys.keySkipSilenceThresholdMode] = restored.skipSilenceThresholdMode.name
            prefs[AppSettingsKeys.keyDefaultSyncConflictPolicy] = restored.defaultSyncConflictPolicy.ifBlank { "KEEP_BOTH" }
            prefs[AppSettingsKeys.keyTransferHistoryRetentionDays] = restored.transferHistoryRetentionDays.coerceIn(0, 365)
            prefs[AppSettingsKeys.keySaveTransferConversionHistory] = restored.saveTransferConversionHistory
            prefs[AppSettingsKeys.keyExcludePrivateHiddenFromHistory] = restored.excludePrivateHiddenFromHistory
            prefs[AppSettingsKeys.keyRemoteAiReadTimeoutSec] = restored.remoteAiReadTimeoutSec.coerceIn(0, 3600)
            prefs[AppSettingsKeys.keyRemoteAiTierPreference] = restored.remoteAiTierPreference.name
            prefs[AppSettingsKeys.keyMusicHeadsetDouble] = restored.musicHeadsetDoubleAction.ifBlank { "NEXT_TRACK" }
            prefs[AppSettingsKeys.keyMusicHeadsetTriple] = restored.musicHeadsetTripleAction.ifBlank { "PREVIOUS_TRACK" }
            prefs[AppSettingsKeys.keyMusicHeadsetLong] = restored.musicHeadsetLongAction.ifBlank { "TOGGLE_FAVORITE" }
            prefs[AppSettingsKeys.keyLanServerScopedRootPath] = restored.lanServerScopedRootPath
            prefs[AppSettingsKeys.keyLanServerEnableFtp] = restored.lanServerEnableFtp
            prefs[AppSettingsKeys.keyLanServerFtpPort] = restored.lanServerFtpPort.coerceIn(1024, 65535)
            prefs[AppSettingsKeys.keyLanServerRequireFtpsTls] = restored.lanServerRequireFtpsTls
            prefs[AppSettingsKeys.keyLanServerEnableWebDav] = restored.lanServerEnableWebDav
            prefs[AppSettingsKeys.keyLanServerWebDavPort] = restored.lanServerWebDavPort.coerceIn(1024, 65535)
            prefs[AppSettingsKeys.keyLanServerEnableSmb] = restored.lanServerEnableSmb
            prefs[AppSettingsKeys.keyLanServerSmbPort] = restored.lanServerSmbPort.coerceIn(1024, 65535)
            prefs[AppSettingsKeys.keyLanServerSmbShareName] = restored.lanServerSmbShareName
            prefs[AppSettingsKeys.keyLanServerReadOnly] = restored.lanServerReadOnly
            prefs[AppSettingsKeys.keyLanServerRequireAuth] = restored.lanServerRequireAuth
            prefs[AppSettingsKeys.keyLanServerAllowAnonymousRead] = restored.lanServerAllowAnonymousRead
            prefs[AppSettingsKeys.keyLanServerIdleTimeoutMinutes] = restored.lanServerIdleTimeoutMinutes.coerceIn(0, 240)
            prefs[AppSettingsKeys.keyLanServerRootPortForwarding] = restored.lanServerRootPortForwarding
            prefs[AppSettingsKeys.keyMusicAllowedFolderBuckets] = effectiveMusicAllowedFolders
            prefs[AppSettingsKeys.keyMusicHiddenArtists] = effectiveMusicHiddenArtists
            prefs[AppSettingsKeys.keyMusicHiddenAlbums] = effectiveMusicHiddenAlbums
            prefs[AppSettingsKeys.keyMusicSourceFilter] = restored.musicSourceFilter.ifBlank { AppSettings.DEFAULT_MUSIC_SOURCE_FILTER }
            prefs[AppSettingsKeys.keyMusicSurfaceGroupByGenre] = restored.musicSurfaceGroupByGenre
            prefs[AppSettingsKeys.keyNavidromeWifiStreamQuality] = restored.navidromeWifiStreamQuality
            prefs[AppSettingsKeys.keyNavidromeRemoteStreamQuality] = restored.navidromeRemoteStreamQuality
            prefs[AppSettingsKeys.keyStreamReadAheadBufferSec] = restored.streamReadAheadBufferSec.coerceIn(5, 180)
            prefs[AppSettingsKeys.keyNavidromeOfflineCacheCapGb] = restored.navidromeOfflineCacheCapGb.coerceIn(1, 100)
            prefs[AppSettingsKeys.keyJellyfinRemoteMaxBitrateMbps] = restored.jellyfinRemoteMaxBitrateMbps.coerceIn(1, 120)
            prefs[AppSettingsKeys.keyJellyfinRemoteMaxResHeight] = restored.jellyfinRemoteMaxResolutionHeight.coerceIn(360, 2160)
            prefs[AppSettingsKeys.keyJellyfinOfflineCacheCapGb] = restored.jellyfinOfflineCacheCapGb.coerceIn(1, 200)
            prefs[AppSettingsKeys.keyAudiobookshelfOfflineCacheCapGb] = restored.audiobookshelfOfflineCacheCapGb.coerceIn(1, 200)
            prefs[AppSettingsKeys.keyPodcastAutoDownloadOnWifi] = restored.podcastAutoDownloadOnWifi
            prefs[AppSettingsKeys.keyPodcastAutoDownloadRequiresCharging] = restored.podcastAutoDownloadRequiresCharging
            prefs[AppSettingsKeys.keyPodcastPrunePlayedAfterHours] = restored.podcastPrunePlayedAfterHours
            prefs[AppSettingsKeys.keyPodcastRefreshIntervalHours] = restored.podcastRefreshIntervalHours.coerceIn(0, 24)
            prefs[AppSettingsKeys.keyRadioHeadsetPauseBehavior] = restored.radioHeadsetPauseBehavior.name
            prefs[AppSettingsKeys.keyRadioHideStationLogos] = restored.radioHideStationLogos
            val safeBoosterCap = restored.volumeBoosterMaxCapPercent.coerceIn(10, 100)
            prefs[AppSettingsKeys.keyVolumeBoosterMaxCapPercent] = safeBoosterCap
            prefs[AppSettingsKeys.keyVolumeBoosterBoostPercent] = restored.volumeBoosterBoostPercent.coerceIn(0, safeBoosterCap)
            prefs[AppSettingsKeys.keyVolumeBoosterCurve] = restored.volumeBoosterCurve.ifBlank { "LINEAR_DB" }
            prefs[AppSettingsKeys.keyVolumeBoosterExternalApps] = restored.volumeBoosterExternalApps
            prefs[AppSettingsKeys.keyVolumeBoosterAntiClipEnabled] = restored.volumeBoosterAntiClipEnabled
            prefs[AppSettingsKeys.keyVolumeBoosterAutoResetHeadset] = restored.volumeBoosterAutoResetHeadset
            prefs[AppSettingsKeys.keyVolumeBoosterPerOutputMemory] = restored.volumeBoosterPerOutputMemory
            prefs[AppSettingsKeys.keyVolumeBoosterSavedPerOutputJson] = restored.volumeBoosterSavedPerOutputJson.ifBlank { "{}" }
            prefs[AppSettingsKeys.keyVolumeBoosterSafetyAccepted] = restored.volumeBoosterSafetyAccepted
            prefs[AppSettingsKeys.keyVolumeBoosterHighCapAccepted] = restored.volumeBoosterHighCapAccepted
            prefs[AppSettingsKeys.keyVolumeBoosterLastNonZeroPercent] = restored.volumeBoosterLastNonZeroPercent.coerceIn(1, safeBoosterCap)
            prefs[AppSettingsKeys.keyVolumeBoosterLevelerMode] = restored.volumeBoosterLevelerMode.ifBlank { "OFF" }
            prefs[AppSettingsKeys.keyVolumeBoosterLastActiveLevelerMode] = restored.volumeBoosterLastActiveLevelerMode.ifBlank { "MOVIE_NIGHT" }
            prefs[AppSettingsKeys.keyVolumeBoosterLevelerStrengthPercent] = restored.volumeBoosterLevelerStrengthPercent.coerceIn(25, 100)
            prefs[AppSettingsKeys.keyVolumeBoosterVoiceClarityLift] = restored.volumeBoosterVoiceClarityLift
            prefs[AppSettingsKeys.keyVolumeBoosterAutoVideoLeveler] = restored.volumeBoosterAutoVideoLeveler
            prefs[AppSettingsKeys.keyVolumeBoosterExcludedPackages] = restored.volumeBoosterExcludedPackages
                .mapNotNull { it.trim().lowercase(java.util.Locale.US).takeIf { p -> p.isNotEmpty() } }
                .toSet()
            prefs[AppSettingsKeys.keyShowVideosInAndroidAuto] = restored.showVideosInAndroidAuto
            prefs[AppSettingsKeys.keyAutoVoiceFocusInCar] = restored.autoVoiceFocusInCar
            prefs[AppSettingsKeys.keyIncludeUnlockedHiddenInAndroidAuto] = restored.includeUnlockedHiddenInAndroidAuto
            prefs[AppSettingsKeys.keyPdfColorTheme] = restored.pdfColorTheme
            prefs[AppSettingsKeys.keyComicReadingMode] = restored.comicReadingMode
            prefs[AppSettingsKeys.keyComicTrimWhitespace] = restored.comicTrimWhitespace
            prefs[AppSettingsKeys.keyEpubTheme] = restored.epubTheme
            prefs[AppSettingsKeys.keyEpubFontFamily] = restored.epubFontFamily
            prefs[AppSettingsKeys.keyEpubFontSizeSp] = restored.epubFontSizeSp.coerceIn(12, 32)
            prefs[AppSettingsKeys.keyEpubLineHeightPct] = (restored.epubLineHeightMultiplier * 100f).toInt().coerceIn(115, 220)
            prefs[AppSettingsKeys.keyEpubMarginDp] = restored.epubMarginDp.coerceIn(8, 48)
            val effectiveEligibleScopes = if (mergeCollections) {
                current.eligibleFoldersOnlyScopes + restored.eligibleFoldersOnlyScopes
            } else {
                restored.eligibleFoldersOnlyScopes
            }
            prefs[AppSettingsKeys.keyEligibleFoldersOnlyScopes] = effectiveEligibleScopes.mapTo(LinkedHashSet()) { it.name }
            prefs[AppSettingsKeys.keyProCameraPresetsJson] = if (mergeCollections) {
                com.danielsapps.suite1337.core.camera.pro.ProCameraPresetCodec.mergeJson(
                    current.proCameraPresetsJson,
                    restored.proCameraPresetsJson
                )
            } else {
                restored.proCameraPresetsJson.ifBlank { "{}" }
            }
            if (!mergeCollections || current.photoScanStickyDateIso.isBlank()) {
                prefs[AppSettingsKeys.keyPhotoScanStickyDateIso] = restored.photoScanStickyDateIso.trim()
            }
            AppSettingsAppBackupCodec.writeToPrefs(
                prefs = prefs,
                restored = restored,
                existingStarred = current.apkBackupStarredPackages,
                mergeCollections = mergeCollections
            )
            AppSettingsSecurityCodec.writeToPrefs(prefs = prefs, restored = restored)
            AppSettingsNotepadCodec.writeToPrefs(
                prefs = prefs,
                restored = restored,
                existingMacrosJson = current.notepadSavedMacrosJson,
                mergeCollections = mergeCollections
            )
        }

        resolveFavoriteMediaDao()?.let { favDao ->
            runCatching {
                val entities = effectiveFavorites.map { FavoriteMediaEntity(uri = it) }
                if (mergeCollections) {
                    favDao.insertAllChunked(entities)
                } else {
                    favDao.replaceAllChunked(entities)
                }
            }
        }

        resolveFolderTagDao()?.let { dao ->
            runCatching {
                dao.updateBatchOverrides(
                    upserts = effectiveTagSets.map { (bucketId, tags) ->
                        FolderTagOverrideEntity(
                            bucketId = bucketId,
                            tagsCsv = tags.joinToString(",") { it.name }
                        )
                    },
                    deletes = emptyList()
                )
            }
        }
    }

