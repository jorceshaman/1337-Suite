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
import com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout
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

enum class HiddenFoldersAutoHidePolicy {
    /** Default: stays visible while minimized; hides on cold start, root Activity close, or Recents swipe. */
    ON_COMPLETELY_CLOSED,
    /** Immediately hides and re-locks when the app moves to the background (`ON_STOP`). */
    ON_BACKGROUND,
    /** Persists visibility across restarts until manually hidden (still gated by privacy auth per cold start). */
    NEVER_MANUAL_ONLY;

    companion object {
        fun fromStored(raw: String?): HiddenFoldersAutoHidePolicy =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: ON_COMPLETELY_CLOSED
    }
}

enum class LanGalleryVisibilityPolicy(
    @param:androidx.annotation.StringRes @get:androidx.annotation.StringRes val titleRes: Int,
    @param:androidx.annotation.StringRes @get:androidx.annotation.StringRes val subtitleRes: Int
) {
    PER_FOLDER_SETTING(
        titleRes = com.danielsapps.suite1337.R.string.settings_lan_gallery_policy_per_folder,
        subtitleRes = com.danielsapps.suite1337.R.string.settings_lan_gallery_policy_per_folder_desc
    ),
    TIE_ALL_TO_HIDDEN_TOGGLE(
        titleRes = com.danielsapps.suite1337.R.string.settings_lan_gallery_policy_tie_all,
        subtitleRes = com.danielsapps.suite1337.R.string.settings_lan_gallery_policy_tie_all_desc
    ),
    HIDE_ALL_LAN_FOLDERS(
        titleRes = com.danielsapps.suite1337.R.string.settings_lan_gallery_policy_hide_all,
        subtitleRes = com.danielsapps.suite1337.R.string.settings_lan_gallery_policy_hide_all_desc
    );

    companion object {
        fun fromStored(raw: String?): LanGalleryVisibilityPolicy =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: PER_FOLDER_SETTING
    }
}

enum class ExplorerBackScrollBehavior {
    RETURN_TO_PREVIOUS_SPOT,
    SCROLL_TO_TOP;

    companion object {
        fun fromStored(raw: String?): ExplorerBackScrollBehavior =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: RETURN_TO_PREVIOUS_SPOT
    }
}

enum class AppThemeMode {
    DARK,
    AMOLED_BLACK,
    SYSTEM,
    LIGHT;

    companion object {
        fun fromStored(raw: String?): AppThemeMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: DARK
    }
}

enum class AudiobookSmartRewindMode {
    OFF,
    AUTO,
    FIXED_10S,
    FIXED_30S;

    companion object {
        fun fromStored(raw: String?): AudiobookSmartRewindMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: AUTO
    }
}

enum class SkipSilenceThresholdMode(val thresholdDb: Float) {
    GENTLE(-35f),
    BALANCED(-30f),
    AGGRESSIVE(-24f);

    companion object {
        fun fromStored(raw: String?): SkipSilenceThresholdMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: BALANCED
    }
}

enum class RemoteAiTierPreference {
    PREFER_TIER1_LAN,
    TIER1_LAN_ONLY,
    PREFER_TIER2_REMOTE;

    companion object {
        fun fromStored(raw: String?): RemoteAiTierPreference =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: PREFER_TIER1_LAN
    }
}

enum class RadioHeadsetPauseBehavior {
    STOP_STREAM_SAVE_DATA,
    TIMESHIFT_BUFFER_PAUSE;

    companion object {
        fun fromStored(raw: String?): RadioHeadsetPauseBehavior =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: STOP_STREAM_SAVE_DATA
    }
}

enum class OpenedMediaBrightnessMode(
    @param:androidx.annotation.StringRes @get:androidx.annotation.StringRes val labelRes: Int,
    @param:androidx.annotation.StringRes @get:androidx.annotation.StringRes val subtitleRes: Int
) {
    SYSTEM_DEFAULT(
        com.danielsapps.suite1337.R.string.settings_opened_brightness_system_label,
        com.danielsapps.suite1337.R.string.settings_opened_brightness_system_sub
    ),
    ALWAYS_100_PERCENT(
        com.danielsapps.suite1337.R.string.settings_opened_brightness_100_label,
        com.danielsapps.suite1337.R.string.settings_opened_brightness_100_sub
    ),
    CUSTOM_FIXED_LEVEL(
        com.danielsapps.suite1337.R.string.settings_opened_brightness_custom_label,
        com.danielsapps.suite1337.R.string.settings_opened_brightness_custom_sub
    ),
    REMEMBER_LAST_VIEWER_LEVEL(
        com.danielsapps.suite1337.R.string.settings_opened_brightness_remember_label,
        com.danielsapps.suite1337.R.string.settings_opened_brightness_remember_sub
    );

    companion object {
        fun fromStored(raw: String?): OpenedMediaBrightnessMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: SYSTEM_DEFAULT
    }
}

enum class HistoryRetentionPolicy(
    val days: Int,
    @param:androidx.annotation.StringRes @get:androidx.annotation.StringRes val labelRes: Int
) {
    FOREVER(0, com.danielsapps.suite1337.R.string.settings_history_retention_forever),
    DAYS_30(30, com.danielsapps.suite1337.R.string.settings_history_retention_30d),
    DAYS_7(7, com.danielsapps.suite1337.R.string.settings_history_retention_7d),
    HOURS_24(1, com.danielsapps.suite1337.R.string.settings_history_retention_1d);

    val maxAgeMs: Long?
        get() = if (days <= 0) null else days.toLong() * 86_400_000L

    companion object {
        fun fromDays(days: Int): HistoryRetentionPolicy =
            entries.firstOrNull { it.days == days } ?: when {
                days <= 0 -> FOREVER
                days <= 1 -> HOURS_24
                days <= 7 -> DAYS_7
                else -> DAYS_30
            }
    }
}

data class AppSettings(
    // First-Run Setup Wizard & Local AI Defaults
    val hasCompletedSetup: Boolean = false,
    val hasCompletedAppCacheThumbPurgeV1: Boolean = false,
    val aiModelSelectionAuto: Boolean = true,
    val preferredAiModelsByCapability: Map<String, String> = emptyMap(),
    val allowMobileDataTransfers: Boolean = true,
    val autoTagNewPhotosWhenCharging: Boolean = false,
    val idleScreenshotOcrIndexingEnabled: Boolean = false,
    val autoStripGpsSerialsOnShare: Boolean = false,
    val allowByokCloudAi: Boolean = false,
    val hardBlockCloudAi: Boolean = false,

    // Feature visibility
    val showAllFeatures: Boolean = true,
    val hiddenFeatureIds: Set<String> = emptySet(),

    // Navigation & Startup
    val defaultStartDestination: String = DEFAULT_START_DESTINATION,
    val appThemeMode: AppThemeMode = AppThemeMode.DARK,
    val drawerSectionOrder: List<String> = emptyList(),
    val drawerSubItemOrder: Map<String, List<String>> = emptyMap(),
    val expandedDrawerGroupIds: Set<String> = DEFAULT_EXPANDED_DRAWER_GROUPS,

    // Gallery, Privacy & Storage
    val galleryViewMode: GalleryViewMode = GalleryViewMode.FOLDERS,
    /** Effective visibility for `.nomedia` / dot folders (session-only unless policy is `NEVER_MANUAL_ONLY`). */
    val showHiddenFolders: Boolean = false,
    val hiddenFoldersAutoHidePolicy: HiddenFoldersAutoHidePolicy = HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED,
    val lanGalleryVisibilityPolicy: LanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    val showUnlockedLanFolders: Boolean = true,
    /** Auto-hide delay in seconds for `MediaViewerScreen` video controls (`0` = Never / manual tap only). */
    val videoControlsAutoHideSeconds: Int = DEFAULT_VIDEO_CONTROLS_AUTO_HIDE_SECONDS,
    /** Global per-window brightness policy applied across all opened photos, RAWs, and videos. */
    val openedMediaBrightnessMode: OpenedMediaBrightnessMode = OpenedMediaBrightnessMode.SYSTEM_DEFAULT,
    val openedMediaCustomBrightnessPercent: Int = 100,
    val rememberedViewerBrightnessPercent: Int = -1,
    val videoHorizontalDragSeekEnabled: Boolean = true,
    val allowVolumeKeyBoostOver100: Boolean = false,
    val requirePrivacyAuth: Boolean = false,
    val filterMode: FolderFilterMode = FolderFilterMode.EXCLUDE_MODE,
    val excludedBucketIds: Set<String> = emptySet(),
    val includedBucketIds: Set<String> = emptySet(),
    val protectedBucketIds: Set<String> = emptySet(),
    val pinnedBucketIds: Set<String> = emptySet(),
    val favoriteUris: Set<String> = emptySet(),
    val customFolderCovers: Map<String, String> = emptyMap(),
    val folderMediaTypeFilter: FolderMediaTag? = null,
    val groupFoldersByMediaType: Boolean = false,
    /** Roll Ringtones, Notifications, Alarms and media/audio directories into one "Ringtones & Notifications" parent card. */
    val collapseSystemAudioFolders: Boolean = true,
    /** Show only the top-level card for multi-level directory trees in Folders View. */
    val collapseNestedFolderTrees: Boolean = false,
    /** Visible subfolder nesting depth (0..3) when [collapseNestedFolderTrees] is enabled. */
    val subfolderGroupingMaxDepth: Int = DEFAULT_SUBFOLDER_GROUPING_MAX_DEPTH,
    /** Subfolder display mode inside `FolderDetailScreen` (top grid tiles vs. horizontal strip). */
    val folderDetailSubfolderLayout: FolderDetailSubfolderLayout = FolderDetailSubfolderLayout.TOP_GRID_TILES,
    /** Serialized user "Group Under Parent Card" groups (see `FolderRollup.parseUserGroups`). */
    val userFolderGroups: Set<String> = emptySet(),
    /** SAF tree roots granted as the `.nomedia` discovery fallback when All-files access is unavailable. */
    val nomediaSafTreeUris: Set<String> = emptySet(),
    val manualFolderTagSets: Map<String, Set<FolderMediaTag>> = emptyMap(),
    val manualFolderTags: Map<String, FolderMediaTag> = manualFolderTagSets.mapValues {
        FolderMediaClassifier.resolvePrimaryTag(it.value)
    },
    val folderGridColumns: Int = GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS,
    val mediaGridColumns: Int = GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    val gridColumns: Int = mediaGridColumns,
    val thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    val sortOption: GallerySortOption = GallerySortOption.DATE_DESC,
    val recycleBinEnabled: Boolean = true,
    val recycleBinRetentionDays: Int = 30,

    // Export Paths, Filename Templates & Auto-Upload Hook
    val customExportTreeUri: String? = null,
    val customExportDisplayName: String? = null,
    val exportFilenameTemplate: String = DEFAULT_EXPORT_FILENAME_TEMPLATE,
    val exportCollisionRule: ExportCollisionRule = ExportCollisionRule.AUTO_INCREMENT,
    val autoUploadExportsEnabled: Boolean = false,
    val autoUploadTargetServiceId: String? = null,
    val autoUploadRemotePath: String = "",

    // Editing & Smart Share Defaults
    val defaultVideoCodec: VideoCodecOption = VideoCodecOption.H264,
    val defaultAudioCodec: AudioCodecOption = AudioCodecOption.AAC,
    val defaultImageFormat: ImageOutputFormat = ImageOutputFormat.JPEG,
    val strictSizeCapDefault: Boolean = false,
    val saveSmartShareToGalleryDefault: Boolean = false,
    val enableCustomFfmpegConsole: Boolean = false,

    // Playback & Scanner Defaults
    val defaultPlayerEngine: PlayerEnginePreference = PlayerEnginePreference.AUTO,
    val autoPipEnabled: Boolean = true,
    val backgroundAudioEnabled: Boolean = true,
    val midiSoundFontPath: String? = null,
    val midiSoundFontDisplayName: String? = null,
    val scanExactDuplicatesDefault: Boolean = true,
    val scanSimilarPhotosDefault: Boolean = true,
    val scanCorruptFilesDefault: Boolean = true,
    val deepCorruptDecodeDefault: Boolean = false,
    val defaultDuplicateStrategy: DuplicateSelectionStrategy = DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY,

    // File Explorer Workspace
    val explorerOpenTabsRaw: String = "",
    val explorerHomeTabsRaw: String = "",
    val explorerActiveTabIndex: Int = 0,
    val explorerBookmarksRaw: String = "",
    val explorerSafMountsRaw: String = "",
    val explorerViewMode: String = "COMPACT_LIST",
    val explorerSortField: String = "NATURAL_NUMERIC",
    val explorerSortAscending: Boolean = true,
    val explorerFoldersFirst: Boolean = true,
    val explorerShowHiddenFiles: Boolean = false,
    val explorerBackScrollBehavior: ExplorerBackScrollBehavior = ExplorerBackScrollBehavior.RETURN_TO_PREVIOUS_SPOT,
    val explorerRemoteThumbMode: String = "SHARED_PACK",
    val thumbnailsRootFolderPath: String = DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH,
    val explorerShowThumbnails: Boolean = true,
    val hasMigratedMirroredThumbDbV1: Boolean = false,
    val generateHashesWithThumbnails: Boolean = false,
    val thumbHashScopeMode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode =
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode.ALL_READABLE_FILES,
    val thumbHashFullReadThreshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold =
        com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
    val defaultSyncUseHashVerification: Boolean = true,
    val defaultSyncIgnoreDuplicateHashFiles: Boolean = true,
    val defaultSameNameDifferentHashPolicy: String = "ASK_ON_MANUAL_RENAME_BACKGROUND",

    // Opt-In Privileged Explorer Backends (strictly false by default; never auto-prompt on startup)
    val explorerEnableShizuku: Boolean = false,
    val explorerEnableRoot: Boolean = false,

    // Cryptomator Vault Bookmarks & Batch Rename Presets
    val cryptomatorBookmarksRaw: String = "",
    val renamePresetsRaw: String = "",

    // External Automation (Tasker / MacroDroid) — strictly off by default
    val externalAutomationEnabled: Boolean = false,
    val automationAllowSyncPair: Boolean = true,
    val automationAllowAiWorkflow: Boolean = true,
    val automationAllowLocalServer: Boolean = true,

    // On-Device LAN File Server Host
    val lanServerScopedRootPath: String = "",
    val lanServerEnableFtp: Boolean = true,
    val lanServerFtpPort: Int = 2121,
    val lanServerRequireFtpsTls: Boolean = false,
    val lanServerEnableWebDav: Boolean = true,
    val lanServerWebDavPort: Int = 8080,
    val lanServerEnableSmb: Boolean = true,
    val lanServerSmbPort: Int = 4445,
    val lanServerSmbShareName: String = "Suite1337",
    val lanServerReadOnly: Boolean = true,
    val lanServerRequireAuth: Boolean = true,
    val lanServerAllowAnonymousRead: Boolean = false,
    val lanServerIdleTimeoutMinutes: Int = 15,
    val lanServerRootPortForwarding: Boolean = false,

    // Music Surface & Non-Destructive Visibility Scope
    val musicAllowedFolderBuckets: Set<String> = emptySet(),
    val musicHiddenArtists: Set<String> = emptySet(),
    val musicHiddenAlbums: Set<String> = emptySet(),
    val musicSourceFilter: String = DEFAULT_MUSIC_SOURCE_FILTER,
    val musicSurfaceGroupByGenre: Boolean = false,

    // Full n7player DSP, Playback Transitions, Skin & Headset Mapping
    val musicEqUserPresetsJson: String = "[]",
    val musicDspOutputProfilesJson: String = "{}",
    val musicAutoOutputProfilesEnabled: Boolean = false,
    val musicPerBtDeviceProfiles: Boolean = true,
    val musicReplayGainMode: String = "OFF",
    val musicReplayGainPreventClipping: Boolean = true,
    val musicSoftLimiterEnabled: Boolean = true,
    val musicPeqEnabled: Boolean = false,
    val musicPeqBandsJson: String = "[]",
    val musicPeqPreampDb: Float = 0f,
    val musicBs2bPreset: String = "OFF",
    val musicBs2bCutoffHz: Int = 700,
    val musicBs2bFeedDb: Float = 4.5f,
    val bitPerfectUsbDacEnabled: Boolean = false,
    val musicCrossfadeSeconds: Int = 0,
    val musicSmoothPauseResumeFade: Boolean = false,
    val musicPlayerSkin: String = "DYNAMIC_COVER_MATERIAL_YOU",
    val musicVisualizerStyle: String = "ALBUM_ART",
    val audiobookSmartRewindMode: AudiobookSmartRewindMode = AudiobookSmartRewindMode.AUTO,
    val audiobookSleepTimerDefaultPreset: String = "MIN_30",
    val audiobookSleepFadeOutEnabled: Boolean = true,
    val audiobookSleepChimeEnabled: Boolean = true,
    val audiobookShakeToExtendEnabled: Boolean = false,
    val audiobookShakeSensitivity: String = "MEDIUM",
    val audiobookFaceDownPauseEnabled: Boolean = false,
    val audiobookFaceDownAutoResumeEnabled: Boolean = true,
    val skipSilenceThresholdMode: SkipSilenceThresholdMode = SkipSilenceThresholdMode.BALANCED,
    val defaultSyncConflictPolicy: String = "KEEP_BOTH",
    val transferHistoryRetentionDays: Int = DEFAULT_TRANSFER_HISTORY_RETENTION_DAYS,
    val saveTransferConversionHistory: Boolean = true,
    val excludePrivateHiddenFromHistory: Boolean = true,
    val remoteAiReadTimeoutSec: Int = DEFAULT_REMOTE_AI_READ_TIMEOUT_SEC,
    val remoteAiTierPreference: RemoteAiTierPreference = RemoteAiTierPreference.PREFER_TIER1_LAN,
    val musicHeadsetDoubleAction: String = "NEXT_TRACK",
    val musicHeadsetTripleAction: String = "PREVIOUS_TRACK",
    val musicHeadsetLongAction: String = "TOGGLE_FAVORITE",

    // Navidrome / OpenSubsonic streaming & offline cache preferences
    val navidromeWifiStreamQuality: String = DEFAULT_NAVIDROME_WIFI_QUALITY,
    val navidromeRemoteStreamQuality: String = DEFAULT_NAVIDROME_REMOTE_QUALITY,
    val streamReadAheadBufferSec: Int = DEFAULT_STREAM_READ_AHEAD_BUFFER_SEC,
    val navidromeOfflineCacheCapGb: Int = DEFAULT_NAVIDROME_CACHE_CAP_GB,

    // Jellyfin / Emby remote transcoding & offline cache preferences
    val jellyfinRemoteMaxBitrateMbps: Int = DEFAULT_JELLYFIN_REMOTE_MAX_BITRATE_MBPS,
    val jellyfinRemoteMaxResolutionHeight: Int = DEFAULT_JELLYFIN_REMOTE_MAX_RES_HEIGHT,
    val jellyfinOfflineCacheCapGb: Int = DEFAULT_JELLYFIN_CACHE_CAP_GB,

    // Audiobookshelf offline cache & Podcast background download / pruning preferences
    val audiobookshelfOfflineCacheCapGb: Int = DEFAULT_AUDIOBOOKSHELF_CACHE_CAP_GB,
    val podcastAutoDownloadOnWifi: Boolean = false,
    val podcastAutoDownloadRequiresCharging: Boolean = false,
    val podcastPrunePlayedAfterHours: Int = DEFAULT_PODCAST_PRUNE_HOURS,
    val podcastRefreshIntervalHours: Int = DEFAULT_PODCAST_REFRESH_HOURS,

    // Internet Radio preferences
    val radioHeadsetPauseBehavior: RadioHeadsetPauseBehavior = RadioHeadsetPauseBehavior.STOP_STREAM_SAVE_DATA,
    val radioHideStationLogos: Boolean = false,

    // Volume Booster preferences (persisted & included in .1337backup v2)
    val volumeBoosterBoostPercent: Int = 0,
    val volumeBoosterMaxCapPercent: Int = 60,
    val volumeBoosterCurve: String = "LINEAR_DB",
    val volumeBoosterExternalApps: Boolean = false,
    val volumeBoosterAntiClipEnabled: Boolean = true,
    val volumeBoosterAutoResetHeadset: Boolean = true,
    val volumeBoosterPerOutputMemory: Boolean = false,
    val volumeBoosterSavedPerOutputJson: String = "{}",
    val volumeBoosterSafetyAccepted: Boolean = false,
    val volumeBoosterHighCapAccepted: Boolean = false,
    val volumeBoosterLastNonZeroPercent: Int = 25,
    val volumeBoosterLevelerMode: String = "OFF",
    val volumeBoosterLastActiveLevelerMode: String = "MOVIE_NIGHT",
    val volumeBoosterLevelerStrengthPercent: Int = 70,
    val volumeBoosterVoiceClarityLift: Boolean = true,
    val volumeBoosterAutoVideoLeveler: Boolean = false,
    val volumeBoosterExcludedPackages: Set<String> = emptySet(),

    // Android Auto & Car Playback preferences
    val showVideosInAndroidAuto: Boolean = true,
    val autoVoiceFocusInCar: Boolean = false,
    val includeUnlockedHiddenInAndroidAuto: Boolean = false,

    // Document, Comic & EPUB Reader Preferences
    val pdfColorTheme: String = DEFAULT_PDF_COLOR_THEME,
    val comicReadingMode: String = DEFAULT_COMIC_READING_MODE,
    val comicTrimWhitespace: Boolean = false,
    val epubTheme: String = DEFAULT_EPUB_THEME,
    val epubFontFamily: String = DEFAULT_EPUB_FONT_FAMILY,
    val epubFontSizeSp: Int = DEFAULT_EPUB_FONT_SIZE_SP,
    val epubLineHeightMultiplier: Float = DEFAULT_EPUB_LINE_HEIGHT_MULT,
    val epubMarginDp: Int = DEFAULT_EPUB_MARGIN_DP,

    // Scoped Folder Eligibility Filters (included in .1337backup v2)
    val eligibleFoldersOnlyScopes: Set<FolderVisibilityScope> = emptySet(),

    // Pro RAW Camera C1-C3 custom presets JSON (included in .1337backup v2)
    val proCameraPresetsJson: String = "{}",

    // Sticky batch archival date (ISO YYYY-MM-DD) for PhotoScan EXIF DateTimeOriginal
    val photoScanStickyDateIso: String = "",

    // Unattended Post-Quantum Auto-Backup (stores PUBLIC key & schedule ONLY — never private keys)
    val unattendedPqPublicKeyBase64: String = "",
    val unattendedPqKeyIdHex: String = "",
    val unattendedPqKeyCreatedAtMs: Long = 0L,
    val unattendedAutoBackupIntervalHours: Int = 0,
    val unattendedAutoBackupTreeUri: String = "",
    val unattendedAutoBackupFolderLabel: String = "",
    val unattendedAutoBackupIncludeCredentials: Boolean = false,
    val unattendedAutoBackupLastRunAtMs: Long = 0L,

    // App Manager & Installed-App APK/APKS/XAPK Backup Settings (included in .1337backup v2)
    val apkBackupMountId: String = com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions.DEFAULT_BACKUP_MOUNT_ID,
    val apkBackupFolderPath: String = com.danielsapps.suite1337.core.system.appbackup.AppBackupOptions.DEFAULT_BACKUP_FOLDER_PATH,
    val apkBackupFolderLabel: String = "",
    val apkBackupFolderLayout: com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout =
        com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout.PER_APP_SUBFOLDERS,
    val apkAutoBackupMode: com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode =
        com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode.OFF,
    val apkBackupVersionsToKeep: com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep =
        com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep.KEEP_3,
    val apkBackupIncludeObb: Boolean = false,
    val apkBackupIncludeExternalData: Boolean = false,
    val apkBackupIncludeRootData: Boolean = false,
    val apkBackupRequireWifiForRemote: Boolean = true,
    val apkBackupStarredPackages: Set<String> = emptySet(),
    val permissionWatcherSilentAlertsEnabled: Boolean = false,
    // KeePass .kdbx Password & TOTP Vault non-secret preferences (never stores passwords or raw keys)
    val keepassClipboardClearSeconds: Int = AppSettingsSecurityCodec.DEFAULT_CLIPBOARD_CLEAR_SECONDS,
    val keepassAutofillEnabled: Boolean = false,
    val keepassVaultBookmarksJson: String = "[]",
    // Text & Code Editor (Notepad++ parity) non-secret preferences & saved macros (.1337backup v2)
    val notepadSavedMacrosJson: String = "[]",
    val notepadAutoTrimTrailingWhitespaceOnSave: Boolean = false,
    val notepadTabWidth: Int = AppSettingsNotepadCodec.DEFAULT_TAB_WIDTH
) {
    fun isFeatureVisible(feature: AppFeature): Boolean {
        if (!feature.isImplemented) return false
        if (showAllFeatures) return true
        return feature.id !in hiddenFeatureIds
    }

    fun isFeatureIdVisible(featureId: String?): Boolean {
        if (featureId == null) return true
        val feature = AppFeature.fromId(featureId)
        if (feature != null && !feature.isImplemented) return false
        if (showAllFeatures) return true
        return featureId !in hiddenFeatureIds
    }

    /** Hidden Folders is enabled unless the `hidden_folders` feature id is explicitly turned off. */
    val isHiddenFoldersFeatureEnabled: Boolean
        get() = isFeatureIdVisible(AppFeature.HIDDEN_FOLDERS.id)

    val collapseNestedSubfolders: Boolean
        get() = collapseNestedFolderTrees

    val historyRetentionPolicy: HistoryRetentionPolicy
        get() = HistoryRetentionPolicy.fromDays(transferHistoryRetentionDays)

    val isMultiClipMergerVisible: Boolean
        get() = isFeatureVisible(AppFeature.MERGE)

    val isRawLutStudioVisible: Boolean
        get() = isFeatureVisible(AppFeature.RAW_LUT_STUDIO)

    fun isFeatureGroupVisible(features: Collection<AppFeature>): Boolean {
        if (features.isEmpty()) return true
        return features.any { isFeatureVisible(it) }
    }

    val isRecycleBinActive: Boolean
        get() = recycleBinEnabled && isFeatureVisible(AppFeature.RECYCLE_BIN)

    val isExternalCloudByokPermitted: Boolean
        get() = allowByokCloudAi && !hardBlockCloudAi

    fun hasAnyVisibleRemoteStorageFeature(): Boolean =
        listOf(
            AppFeature.IMMICH_SMB_MEDIA,
            AppFeature.SFTP_STORAGE,
            AppFeature.FTPS_STORAGE,
            AppFeature.WEBDAV_STORAGE,
            AppFeature.NEXTCLOUD_STORAGE,
            AppFeature.CLOUD_ACCOUNTS_HUB,
            AppFeature.GOOGLE_DRIVE_STORAGE,
            AppFeature.DROPBOX_STORAGE,
            AppFeature.ONEDRIVE_STORAGE,
            AppFeature.BOX_STORAGE,
            AppFeature.S3_STORAGE
        ).any { isFeatureVisible(it) }

    fun hasAnyVisibleRemoteOrSyncFeature(): Boolean =
        hasAnyVisibleRemoteStorageFeature() ||
            listOf(
                AppFeature.IMMICH,
                AppFeature.NAVIDROME_MUSIC,
                AppFeature.JELLYFIN_VIDEO_TV,
                AppFeature.AUDIOBOOKSHELF,
                AppFeature.NEXTCLOUD_NOTES,
                AppFeature.FOLDER_SYNC,
                AppFeature.IOPAINT_STUDIO,
                AppFeature.IOPAINT_SNAPOTTER,
                AppFeature.AI_VISION_LLM_STUDIO,
                AppFeature.AI_IMAGE_ENHANCER,
                AppFeature.WORKFLOW_BUILDER,
                AppFeature.AI_SUBTITLES_STEMS,
                AppFeature.LOCALSEND_LAN_DROP,
                AppFeature.PAPERLESS_NGX,
                AppFeature.OPDS_BOOKS_COMICS
            ).any { isFeatureVisible(it) } ||
            autoUploadExportsEnabled

    fun isFolderVisible(bucketId: String, isHiddenFolder: Boolean): Boolean {
        if (isHiddenFolder && !showHiddenFolders) return false
        return when (filterMode) {
            FolderFilterMode.EXCLUDE_MODE -> bucketId !in excludedBucketIds
            FolderFilterMode.INCLUDE_ONLY_MODE -> {
                if (includedBucketIds.isEmpty()) true else bucketId in includedBucketIds
            }
        }
    }

    companion object {
        const val DEFAULT_START_DESTINATION = "gallery"
        const val DEFAULT_SUBFOLDER_GROUPING_MAX_DEPTH = 1
        const val MIN_SUBFOLDER_GROUPING_DEPTH = 0
        const val MAX_SUBFOLDER_GROUPING_DEPTH = 3
        const val DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH = "/storage/emulated/0/1337 Suite/Thumbnails"
        const val DEFAULT_VIDEO_CONTROLS_AUTO_HIDE_SECONDS = 3
        val VIDEO_CONTROLS_AUTO_HIDE_OPTIONS: List<Int> = listOf(1, 2, 3, 5, 10, 15, 0)
        const val DEFAULT_MUSIC_SOURCE_FILTER = "ALL"
        const val DEFAULT_NAVIDROME_WIFI_QUALITY = "ORIGINAL"
        const val DEFAULT_NAVIDROME_REMOTE_QUALITY = "OPUS_192K"
        const val DEFAULT_STREAM_READ_AHEAD_BUFFER_SEC = 30
        const val DEFAULT_TRANSFER_HISTORY_RETENTION_DAYS = 30
        const val DEFAULT_REMOTE_AI_READ_TIMEOUT_SEC = 300
        const val DEFAULT_NAVIDROME_CACHE_CAP_GB = 5
        const val DEFAULT_JELLYFIN_REMOTE_MAX_BITRATE_MBPS = 8
        const val DEFAULT_JELLYFIN_REMOTE_MAX_RES_HEIGHT = 1080
        const val DEFAULT_JELLYFIN_CACHE_CAP_GB = 10
        const val DEFAULT_AUDIOBOOKSHELF_CACHE_CAP_GB = 10
        const val DEFAULT_PODCAST_PRUNE_HOURS = 24
        const val DEFAULT_PODCAST_REFRESH_HOURS = 6
        const val DEFAULT_PDF_COLOR_THEME = "ORIGINAL"
        const val DEFAULT_COMIC_READING_MODE = "LEFT_TO_RIGHT"
        const val DEFAULT_EPUB_THEME = "PAPER"
        const val DEFAULT_EPUB_FONT_FAMILY = "SERIF"
        const val DEFAULT_EPUB_FONT_SIZE_SP = 17
        const val DEFAULT_EPUB_LINE_HEIGHT_MULT = 1.5f
        const val DEFAULT_EPUB_MARGIN_DP = 20
        val DEFAULT_EXPANDED_DRAWER_GROUPS: Set<String> = setOf("gallery")
        const val DEFAULT_EXPORT_FILENAME_TEMPLATE = "{original}_edited"
        const val MIN_FOLDER_GRID_COLUMNS = GalleryGridSizing.MIN_FOLDER_GRID_COLUMNS
        const val MAX_FOLDER_GRID_COLUMNS = GalleryGridSizing.MAX_FOLDER_GRID_COLUMNS
        const val MIN_GRID_COLUMNS = GalleryGridSizing.MIN_MEDIA_GRID_COLUMNS
        const val MAX_GRID_COLUMNS = GalleryGridSizing.MAX_MEDIA_GRID_COLUMNS
    }
}

