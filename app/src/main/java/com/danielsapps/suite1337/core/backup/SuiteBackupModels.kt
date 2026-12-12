package com.danielsapps.suite1337.core.backup

import androidx.annotation.StringRes
import com.danielsapps.suite1337.R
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
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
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
import com.danielsapps.suite1337.data.local.AudiobookBookTimelineEntity
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookCompanionLinkEntity
import com.danielsapps.suite1337.data.local.FolderCategoryOverrideEntity
import com.danielsapps.suite1337.data.local.FolderVisibilityRuleEntity
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.data.local.SyncProfileEntity

enum class BackupRestoreMode(
    @param:StringRes @get:StringRes val labelRes: Int,
    @param:StringRes @get:StringRes val descriptionRes: Int,
) {
    MERGE(
        labelRes = R.string.backup_mode_merge_label,
        descriptionRes = R.string.backup_mode_merge_desc,
    ),
    REPLACE(
        labelRes = R.string.backup_mode_replace_label,
        descriptionRes = R.string.backup_mode_replace_desc,
    ),
}

data class SuiteBackupInspectResult(
    val formatVersion: Int,
    val includesServerCredentials: Boolean,
    val pbkdf2Iterations: Int = 0,
    val isUnattendedHybridPq: Boolean = false,
    val keyIdHex: String? = null,
    val argon2MemoryKiB: Int = 0,
    val argon2Iterations: Int = 0,
    val argon2Lanes: Int = 0,
)

data class SuiteRestoreSummary(
    val settingsRestored: Boolean,
    val enhancerPresetsCount: Int,
    val workflowPresetsCount: Int,
    val mediaPresetsCount: Int,
    val syncProfilesCount: Int,
    val customModelEntriesCount: Int,
    val missingCustomModelWeights: List<String>,
    val serverConfigsRestoredCount: Int,
    val skippedServerCredentialsPresentInFile: Boolean,
    val podcastFeedsRestoredCount: Int = 0,
    val customLutsRestoredCount: Int = 0,
    val folderCategoryOverridesCount: Int = 0,
    val folderVisibilityRulesCount: Int = 0,
    val radioStationsRestoredCount: Int = 0,
    val radioSongHistoryRestoredCount: Int = 0,
    val radioAlarmsRestoredCount: Int = 0,
    val radioSchedulesRestoredCount: Int = 0,
    val audiobookTimelinesRestoredCount: Int = 0,
    val audiobookCharacterNotesRestoredCount: Int = 0,
    val audiobookCompanionLinksRestoredCount: Int = 0,
    val includedNetworkGalleryFoldersRestoredCount: Int = 0,
    val pdfVectorSignaturesRestoredCount: Int = 0,
)

data class SuiteBackupArchivePayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val appSettings: AppSettings,
    val syncProfiles: List<SyncProfileEntity> = emptyList(),
    val aiEnhancerPresets: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val mediaPresetsBundle: ImmichJsonObject = ImmichJsonObject(emptyMap()),
    val customAiModelsManifest: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val workflowPresets: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val serverConfigs: List<RemoteServiceConfig>? = null,
    val extraServerProfiles: List<SavedRemoteServerProfile>? = null,
    val podcastOpmlXml: String = "",
    val customLuts: ImmichJsonArray = ImmichJsonArray(emptyList()),
    val automationSecretToken: String? = null,
    val folderCategoryOverrides: List<FolderCategoryOverrideEntity> = emptyList(),
    val folderVisibilityRules: List<FolderVisibilityRuleEntity> = emptyList(),
    val radioStations: List<RadioStationEntity> = emptyList(),
    val radioSongHistory: List<RadioSongHistoryEntity> = emptyList(),
    val radioAlarms: List<RadioAlarmEntity> = emptyList(),
    val radioSchedules: List<RadioScheduleEntity> = emptyList(),
    val audiobookTimelines: List<AudiobookBookTimelineEntity> = emptyList(),
    val audiobookCharacterNotes: List<AudiobookCharacterNoteEntity> = emptyList(),
    val audiobookCompanionLinks: List<AudiobookCompanionLinkEntity> = emptyList(),
    val includedNetworkGalleryFolders: List<IncludedNetworkGalleryFolderEntity> = emptyList(),
    val pdfVectorSignaturesJson: String = "",
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 2
    }
}

object SuiteBackupJsonCodec {

    fun encodePayload(payload: SuiteBackupArchivePayload): String {
        val root = ImmichJson.obj(
            "schemaVersion" to payload.schemaVersion,
            "exportedAtEpochMs" to payload.exportedAtEpochMs,
            "appSettings" to encodeAppSettings(payload.appSettings),
            "syncProfiles" to ImmichJson.arr(payload.syncProfiles.map(::encodeSyncProfile)),
            "aiEnhancerPresets" to payload.aiEnhancerPresets,
            "mediaPresetsBundle" to payload.mediaPresetsBundle,
            "customAiModelsManifest" to payload.customAiModelsManifest,
            "workflowPresets" to payload.workflowPresets,
            "serverConfigs" to payload.serverConfigs?.let { list ->
                ImmichJson.arr(list.map(::encodeRemoteServiceConfig))
            },
            "extraServerProfiles" to payload.extraServerProfiles?.let { list ->
                ImmichJson.arr(
                    list.map { p ->
                        ImmichJson.obj(
                            "profileId" to p.profileId,
                            "config" to encodeRemoteServiceConfig(p.config)
                        )
                    }
                )
            },
            "podcastOpmlXml" to payload.podcastOpmlXml,
            "customLuts" to payload.customLuts,
            "automationSecretToken" to payload.automationSecretToken,
            "folderCategoryOverrides" to ImmichJson.arr(payload.folderCategoryOverrides.map { r ->
                ImmichJson.obj("folderKey" to r.folderKey, "categoryType" to r.categoryType, "updatedAtMs" to r.updatedAtMs)
            }),
            "folderVisibilityRules" to ImmichJson.arr(payload.folderVisibilityRules.map { r ->
                ImmichJson.obj("folderKey" to r.folderKey, "scope" to r.scope, "ruleMode" to r.ruleMode, "updatedAtMs" to r.updatedAtMs)
            }),
            "radioStations" to SuiteBackupRadioCodec.encodeStations(payload.radioStations),
            "radioSongHistory" to SuiteBackupRadioCodec.encodeSongHistory(payload.radioSongHistory),
            "radioAlarms" to SuiteBackupRadioCodec.encodeAlarms(payload.radioAlarms),
            "radioSchedules" to SuiteBackupRadioCodec.encodeSchedules(payload.radioSchedules),
            "audiobookTimelines" to SuiteBackupAudiobookCodec.encodeTimelines(payload.audiobookTimelines),
            "audiobookCharacterNotes" to SuiteBackupAudiobookCodec.encodeCharacterNotes(payload.audiobookCharacterNotes),
            "audiobookCompanionLinks" to SuiteBackupAudiobookCodec.encodeCompanionLinks(payload.audiobookCompanionLinks),
            "includedNetworkGalleryFolders" to SuiteBackupLanGalleryCodec.encode(payload.includedNetworkGalleryFolders),
            "pdfVectorSignaturesJson" to payload.pdfVectorSignaturesJson,
        )
        return ImmichJson.stringify(root)
    }

    fun decodePayload(rawJson: String): SuiteBackupArchivePayload? {
        val root = ImmichJson.parseObjectOrNull(rawJson) ?: return null
        val settingsObj = root.obj("appSettings") ?: return null
        val settings = decodeAppSettings(settingsObj)
        val syncProfiles = root.array("syncProfiles")?.objects()
            ?.mapNotNull(::decodeSyncProfile)
            .orEmpty()
        val serverConfigsArr = root.array("serverConfigs")
        val serverConfigs = serverConfigsArr?.objects()?.mapNotNull(::decodeRemoteServiceConfig)
        val extraServerProfiles = root.array("extraServerProfiles")?.objects()?.mapNotNull { entry ->
            val pid = entry.nonBlankString("profileId") ?: return@mapNotNull null
            val cfgObj = entry.obj("config") ?: return@mapNotNull null
            val cfg = decodeRemoteServiceConfig(cfgObj) ?: return@mapNotNull null
            SavedRemoteServerProfile(pid, cfg)
        }
        return SuiteBackupArchivePayload(
            schemaVersion = root.int("schemaVersion") ?: SuiteBackupArchivePayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = root.long("exportedAtEpochMs") ?: 0L,
            appSettings = settings,
            syncProfiles = syncProfiles,
            aiEnhancerPresets = root.array("aiEnhancerPresets") ?: ImmichJsonArray(emptyList()),
            mediaPresetsBundle = root.obj("mediaPresetsBundle") ?: ImmichJsonObject(emptyMap()),
            customAiModelsManifest = root.array("customAiModelsManifest") ?: ImmichJsonArray(emptyList()),
            workflowPresets = root.array("workflowPresets") ?: ImmichJsonArray(emptyList()),
            serverConfigs = serverConfigs,
            extraServerProfiles = extraServerProfiles,
            podcastOpmlXml = root.string("podcastOpmlXml").orEmpty(),
            customLuts = root.array("customLuts") ?: ImmichJsonArray(emptyList()),
            automationSecretToken = root.nonBlankString("automationSecretToken"),
            folderCategoryOverrides = root.array("folderCategoryOverrides")?.objects()?.mapNotNull { o ->
                val key = o.nonBlankString("folderKey") ?: return@mapNotNull null
                val cat = o.nonBlankString("categoryType") ?: return@mapNotNull null
                FolderCategoryOverrideEntity(key, cat, o.long("updatedAtMs") ?: 0L)
            }.orEmpty(),
            folderVisibilityRules = root.array("folderVisibilityRules")?.objects()?.mapNotNull { o ->
                val key = o.nonBlankString("folderKey") ?: return@mapNotNull null
                val scope = o.nonBlankString("scope") ?: return@mapNotNull null
                val mode = o.nonBlankString("ruleMode") ?: return@mapNotNull null
                FolderVisibilityRuleEntity(key, scope, mode, o.long("updatedAtMs") ?: 0L)
            }.orEmpty(),
            radioStations = SuiteBackupRadioCodec.decodeStations(root.array("radioStations")),
            radioSongHistory = SuiteBackupRadioCodec.decodeSongHistory(root.array("radioSongHistory")),
            radioAlarms = SuiteBackupRadioCodec.decodeAlarms(root.array("radioAlarms")),
            radioSchedules = SuiteBackupRadioCodec.decodeSchedules(root.array("radioSchedules")),
            audiobookTimelines = SuiteBackupAudiobookCodec.decodeTimelines(root.array("audiobookTimelines")),
            audiobookCharacterNotes = SuiteBackupAudiobookCodec.decodeCharacterNotes(root.array("audiobookCharacterNotes")),
            audiobookCompanionLinks = SuiteBackupAudiobookCodec.decodeCompanionLinks(root.array("audiobookCompanionLinks")),
            includedNetworkGalleryFolders = SuiteBackupLanGalleryCodec.decode(root.array("includedNetworkGalleryFolders")),
            pdfVectorSignaturesJson = root.string("pdfVectorSignaturesJson").orEmpty(),
        )
    }

    fun encodeAppSettings(s: AppSettings): ImmichJsonObject = ImmichJson.obj(
        "hasCompletedSetup" to s.hasCompletedSetup,
        "aiModelSelectionAuto" to s.aiModelSelectionAuto,
        "preferredAiModelsByCapability" to encodeStringMap(s.preferredAiModelsByCapability),
        "allowMobileDataTransfers" to s.allowMobileDataTransfers,
        "autoTagNewPhotosWhenCharging" to s.autoTagNewPhotosWhenCharging,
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
        return AppSettings(
            hasCompletedSetup = obj.boolean("hasCompletedSetup") ?: false,
            aiModelSelectionAuto = obj.boolean("aiModelSelectionAuto") ?: true,
            preferredAiModelsByCapability = decodeStringMap(obj.obj("preferredAiModelsByCapability")),
            allowMobileDataTransfers = obj.boolean("allowMobileDataTransfers") ?: true,
            autoTagNewPhotosWhenCharging = obj.boolean("autoTagNewPhotosWhenCharging") ?: false,
            allowByokCloudAi = obj.boolean("allowByokCloudAi") ?: false,
            hardBlockCloudAi = obj.boolean("hardBlockCloudAi") ?: false,
            showAllFeatures = obj.boolean("showAllFeatures") ?: true,
            hiddenFeatureIds = obj.array("hiddenFeatureIds")?.strings()?.toSet().orEmpty(),
            defaultStartDestination = obj.nonBlankString("defaultStartDestination")
                ?: AppSettings.DEFAULT_START_DESTINATION,
            appThemeMode = AppThemeMode.fromStored(obj.string("appThemeMode")),
            drawerSectionOrder = obj.array("drawerSectionOrder")?.strings().orEmpty(),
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
        )
    }

    fun encodeSyncProfile(p: SyncProfileEntity): ImmichJsonObject = ImmichJson.obj(
        "profileId" to p.profileId,
        "name" to p.name,
        "isEnabled" to p.isEnabled,
        "localMountId" to p.localMountId,
        "localPath" to p.localPath,
        "remoteProviderId" to p.remoteProviderId,
        "remoteServiceId" to p.remoteServiceId,
        "remotePath" to p.remotePath,
        "syncMode" to p.syncMode,
        "conflictPolicy" to p.conflictPolicy,
        "includeGlobsRaw" to p.includeGlobsRaw,
        "excludeGlobsRaw" to p.excludeGlobsRaw,
        "includeRegex" to p.includeRegex,
        "excludeRegex" to p.excludeRegex,
        "minSizeBytes" to p.minSizeBytes,
        "maxSizeBytes" to p.maxSizeBytes,
        "hiddenDotfileRule" to p.hiddenDotfileRule,
        "nomediaRule" to p.nomediaRule,
        "authorizeProtectedVaultFolders" to p.authorizeProtectedVaultFolders,
        "useRecycleBinForLocalDeletes" to p.useRecycleBinForLocalDeletes,
        "circuitBreakerEnabled" to p.circuitBreakerEnabled,
        "circuitBreakerMaxDeletePercent" to p.circuitBreakerMaxDeletePercent,
        "circuitBreakerMaxDeleteCount" to p.circuitBreakerMaxDeleteCount,
        "scheduleIntervalMinutes" to p.scheduleIntervalMinutes,
        "allowMobileData" to p.allowMobileData,
        "tier1LanOnly" to p.tier1LanOnly,
        "requiresCharging" to p.requiresCharging,
        "requiresBatteryNotLow" to p.requiresBatteryNotLow,
        "createdAtMs" to p.createdAtMs,
        "updatedAtMs" to p.updatedAtMs,
        "sourceFolderUrisJson" to p.sourceFolderUrisJson,
        "excludedSubfoldersJson" to p.excludedSubfoldersJson,
        "multiFolderLayoutMode" to p.multiFolderLayoutMode,
        "useHashVerification" to p.useHashVerification,
        "ignoreDuplicateHashFiles" to p.ignoreDuplicateHashFiles,
        "sameNameDifferentHashPolicy" to p.sameNameDifferentHashPolicy,
    )

    fun decodeSyncProfile(obj: ImmichJsonObject): SyncProfileEntity? {
        val id = obj.nonBlankString("profileId") ?: return null
        val name = obj.nonBlankString("name") ?: return null
        val rawLocalPath = obj.string("localPath").orEmpty()
        val rawSourcesJson = obj.string("sourceFolderUrisJson").orEmpty()
        val decodedRoots = com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra.resolveRoots(
            com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra.decodePathListJson(rawSourcesJson),
            rawLocalPath
        )
        val normalizedSourcesJson = com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
            .encodePathListJson(decodedRoots)
        val normalizedLocalPath = decodedRoots.firstOrNull() ?: rawLocalPath
        val rawExcludedJson = obj.string("excludedSubfoldersJson").orEmpty()
        val normalizedExcludedJson = com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra
            .encodePathListJson(
                com.danielsapps.suite1337.core.remote.sync.SyncFolderSelectionAlgebra.decodePathListJson(rawExcludedJson)
            )
        val layoutMode = com.danielsapps.suite1337.core.remote.sync.MultiFolderLayoutMode
            .fromName(obj.nonBlankString("multiFolderLayoutMode")).name
        return SyncProfileEntity(
            profileId = id,
            name = name,
            isEnabled = obj.boolean("isEnabled") ?: true,
            localMountId = obj.string("localMountId").orEmpty(),
            localPath = normalizedLocalPath,
            remoteProviderId = obj.string("remoteProviderId").orEmpty(),
            remoteServiceId = obj.nonBlankString("remoteServiceId"),
            remotePath = obj.string("remotePath").orEmpty(),
            syncMode = obj.nonBlankString("syncMode") ?: "ONE_WAY_UPLOAD",
            conflictPolicy = obj.nonBlankString("conflictPolicy") ?: "KEEP_NEWER",
            includeGlobsRaw = obj.string("includeGlobsRaw").orEmpty(),
            excludeGlobsRaw = obj.string("excludeGlobsRaw").orEmpty(),
            includeRegex = obj.string("includeRegex").orEmpty(),
            excludeRegex = obj.string("excludeRegex").orEmpty(),
            minSizeBytes = obj.long("minSizeBytes") ?: 0L,
            maxSizeBytes = obj.long("maxSizeBytes") ?: 0L,
            hiddenDotfileRule = obj.nonBlankString("hiddenDotfileRule") ?: "EXCLUDE_DOTFILES",
            nomediaRule = obj.nonBlankString("nomediaRule") ?: "EXCLUDE_NOMEDIA_FOLDERS",
            authorizeProtectedVaultFolders = obj.boolean("authorizeProtectedVaultFolders") ?: false,
            useRecycleBinForLocalDeletes = obj.boolean("useRecycleBinForLocalDeletes") ?: true,
            circuitBreakerEnabled = obj.boolean("circuitBreakerEnabled") ?: true,
            circuitBreakerMaxDeletePercent = obj.int("circuitBreakerMaxDeletePercent") ?: 25,
            circuitBreakerMaxDeleteCount = obj.int("circuitBreakerMaxDeleteCount") ?: 50,
            scheduleIntervalMinutes = obj.int("scheduleIntervalMinutes") ?: 0,
            allowMobileData = obj.boolean("allowMobileData") ?: false,
            tier1LanOnly = obj.boolean("tier1LanOnly") ?: false,
            requiresCharging = obj.boolean("requiresCharging") ?: false,
            requiresBatteryNotLow = obj.boolean("requiresBatteryNotLow") ?: true,
            createdAtMs = obj.long("createdAtMs") ?: 0L,
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
            sourceFolderUrisJson = normalizedSourcesJson,
            excludedSubfoldersJson = normalizedExcludedJson,
            multiFolderLayoutMode = layoutMode,
            useHashVerification = obj.boolean("useHashVerification") ?: true,
            ignoreDuplicateHashFiles = obj.boolean("ignoreDuplicateHashFiles") ?: true,
            sameNameDifferentHashPolicy = obj.nonBlankString("sameNameDifferentHashPolicy")
                ?: "ASK_ON_MANUAL_RENAME_BACKGROUND",
        )
    }

    fun encodeRemoteServiceConfig(c: RemoteServiceConfig): ImmichJsonObject = ImmichJson.obj(
        "serviceId" to c.serviceId.id,
        "isEnabled" to c.isEnabled,
        "displayLabel" to c.displayLabel,
        "tier1LocalUrl" to c.tier1LocalUrl,
        "tier2HostedUrl" to c.tier2HostedUrl,
        "probePathOverride" to c.probePathOverride,
        "apiKeyOrToken" to c.apiKeyOrToken,
        "refreshToken" to c.refreshToken,
        "username" to c.username,
        "password" to c.password,
        "domainOrShare" to c.domainOrShare,
        "smbDomain" to c.smbDomain,
        "allowKeylessLocalAuth" to c.allowKeylessLocalAuth,
        "modelName" to c.modelName,
        "imageModelName" to c.imageModelName,
        "rpmLimit" to c.rpmLimit,
        "dailyRequestCap" to c.dailyRequestCap,
        "monthlyRequestCap" to c.monthlyRequestCap,
        "dailyTokenCap" to c.dailyTokenCap,
        "monthlyTokenCap" to c.monthlyTokenCap,
        "dailyImageCallCap" to c.dailyImageCallCap,
        "monthlyImageCallCap" to c.monthlyImageCallCap,
        "updatedAtMs" to c.updatedAtMs,
        "remoteRootPath" to c.remoteRootPath,
        "sshPrivateKeyPem" to c.sshPrivateKeyPem,
        "sshPrivateKeyPassphrase" to c.sshPrivateKeyPassphrase,
        "pinnedHostFingerprint" to c.pinnedHostFingerprint,
        "ftpsImplicitTls" to c.ftpsImplicitTls,
        "smbThumbPackEnabled" to c.smbThumbPackEnabled,
        "smbWriteThumbPackToShare" to c.smbWriteThumbPackToShare,
        "oauthClientId" to c.oauthClientId,
        "oauthClientSecret" to c.oauthClientSecret,
        "accessTokenExpiresAtMs" to c.accessTokenExpiresAtMs,
        "oauthScopes" to c.oauthScopes,
        "oauthAccountEmailOrName" to c.oauthAccountEmailOrName,
        "oauthTenantId" to c.oauthTenantId,
        "s3Region" to c.s3Region,
        "s3BucketName" to c.s3BucketName,
        "s3KeyPrefix" to c.s3KeyPrefix,
        "s3ForcePathStyle" to c.s3ForcePathStyle,
        "s3QuotaLimitBytes" to c.s3QuotaLimitBytes,
        "s3SessionToken" to c.s3SessionToken,
        "customHeadersRaw" to c.customHeadersRaw,
        "navidromeMusicFolderId" to c.navidromeMusicFolderId,
        "jellyfinUserId" to c.jellyfinUserId,
        "jellyfinDeviceId" to c.jellyfinDeviceId,
        "absDefaultLibraryId" to c.absDefaultLibraryId,
        "podcastSyncProvider" to c.podcastSyncProvider,
        "gpodderDeviceId" to c.gpodderDeviceId,
        "listenBrainzBackend" to c.listenBrainzBackend,
        "useClassicalTlsFallback" to c.useClassicalTlsFallback,
        "useLegacySshKex" to c.useLegacySshKex,
    )

    fun decodeRemoteServiceConfig(obj: ImmichJsonObject): RemoteServiceConfig? {
        val serviceId = RemoteServiceId.fromId(obj.string("serviceId")) ?: return null
        return RemoteServiceConfig(
            serviceId = serviceId,
            isEnabled = obj.boolean("isEnabled") ?: false,
            displayLabel = obj.nonBlankString("displayLabel") ?: serviceId.displayName,
            tier1LocalUrl = obj.string("tier1LocalUrl").orEmpty(),
            tier2HostedUrl = obj.string("tier2HostedUrl").orEmpty(),
            probePathOverride = obj.string("probePathOverride").orEmpty(),
            apiKeyOrToken = obj.string("apiKeyOrToken").orEmpty(),
            refreshToken = obj.string("refreshToken").orEmpty(),
            username = obj.string("username").orEmpty(),
            password = obj.string("password").orEmpty(),
            domainOrShare = obj.string("domainOrShare").orEmpty(),
            smbDomain = obj.string("smbDomain").orEmpty(),
            allowKeylessLocalAuth = obj.boolean("allowKeylessLocalAuth") ?: false,
            modelName = obj.string("modelName").orEmpty(),
            imageModelName = obj.string("imageModelName").orEmpty(),
            rpmLimit = obj.int("rpmLimit") ?: 15,
            dailyRequestCap = obj.int("dailyRequestCap") ?: 0,
            monthlyRequestCap = obj.int("monthlyRequestCap") ?: 0,
            dailyTokenCap = obj.long("dailyTokenCap") ?: 0L,
            monthlyTokenCap = obj.long("monthlyTokenCap") ?: 0L,
            dailyImageCallCap = obj.int("dailyImageCallCap") ?: 0,
            monthlyImageCallCap = obj.int("monthlyImageCallCap") ?: 0,
            updatedAtMs = obj.long("updatedAtMs") ?: 0L,
            remoteRootPath = obj.string("remoteRootPath").orEmpty(),
            sshPrivateKeyPem = obj.string("sshPrivateKeyPem").orEmpty(),
            sshPrivateKeyPassphrase = obj.string("sshPrivateKeyPassphrase").orEmpty(),
            pinnedHostFingerprint = obj.string("pinnedHostFingerprint").orEmpty(),
            ftpsImplicitTls = obj.boolean("ftpsImplicitTls") ?: false,
            smbThumbPackEnabled = obj.boolean("smbThumbPackEnabled") ?: true,
            smbWriteThumbPackToShare = obj.boolean("smbWriteThumbPackToShare") ?: false,
            oauthClientId = obj.string("oauthClientId").orEmpty(),
            oauthClientSecret = obj.string("oauthClientSecret").orEmpty(),
            accessTokenExpiresAtMs = obj.long("accessTokenExpiresAtMs") ?: 0L,
            oauthScopes = obj.string("oauthScopes").orEmpty(),
            oauthAccountEmailOrName = obj.string("oauthAccountEmailOrName").orEmpty(),
            oauthTenantId = obj.nonBlankString("oauthTenantId") ?: "common",
            s3Region = obj.nonBlankString("s3Region") ?: "us-east-1",
            s3BucketName = obj.string("s3BucketName").orEmpty(),
            s3KeyPrefix = obj.string("s3KeyPrefix").orEmpty(),
            s3ForcePathStyle = obj.boolean("s3ForcePathStyle") ?: true,
            s3QuotaLimitBytes = obj.long("s3QuotaLimitBytes") ?: 0L,
            s3SessionToken = obj.string("s3SessionToken").orEmpty(),
            customHeadersRaw = obj.string("customHeadersRaw").orEmpty(),
            navidromeMusicFolderId = obj.int("navidromeMusicFolderId"),
            jellyfinUserId = obj.string("jellyfinUserId").orEmpty(),
            jellyfinDeviceId = obj.string("jellyfinDeviceId").orEmpty(),
            absDefaultLibraryId = obj.string("absDefaultLibraryId").orEmpty(),
            podcastSyncProvider = obj.nonBlankString("podcastSyncProvider") ?: "GPODDER_V2",
            gpodderDeviceId = obj.nonBlankString("gpodderDeviceId") ?: "suite1337-android",
            listenBrainzBackend = obj.nonBlankString("listenBrainzBackend") ?: "LISTENBRAINZ",
            useClassicalTlsFallback = obj.boolean("useClassicalTlsFallback") ?: false,
            useLegacySshKex = obj.boolean("useLegacySshKex") ?: false,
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
