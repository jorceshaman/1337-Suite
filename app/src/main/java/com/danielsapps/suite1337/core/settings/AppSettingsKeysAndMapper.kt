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
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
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

internal object AppSettingsKeys {
    // Existing Gallery keys (preserved for seamless upgrade)
    val keyViewMode = stringPreferencesKey("gallery_view_mode")
    val keyShowHidden = booleanPreferencesKey("show_hidden_folders")
    val keyPersistedShowHidden = booleanPreferencesKey("persisted_show_hidden_folders")
    val keyHiddenFoldersAutoHidePolicy = stringPreferencesKey("hidden_folders_auto_hide_policy")
    val keyLanGalleryVisibilityPolicy = stringPreferencesKey("lan_gallery_visibility_policy")
    val keyShowUnlockedLanFolders = booleanPreferencesKey("show_unlocked_lan_folders")
    val keyVideoControlsAutoHideSeconds = intPreferencesKey("video_controls_auto_hide_seconds")
    val keyFilterMode = stringPreferencesKey("folder_filter_mode")
    val keyExcludedBuckets = stringSetPreferencesKey("excluded_bucket_ids")
    val keyIncludedBuckets = stringSetPreferencesKey("included_bucket_ids")
    val keyGridColumns = intPreferencesKey("grid_columns")
    val keyFolderGridColumns = intPreferencesKey("folder_grid_columns")
    val keyMediaGridColumns = intPreferencesKey("media_grid_columns")
    val keyThumbnailFitMode = stringPreferencesKey("thumbnail_fit_mode")
    val keySortOption = stringPreferencesKey("sort_option")

    // Hidden folder visibility is strictly session-only in memory; never persisted across launches.

    // Folder organization, pins, favorites & custom covers
    val keyPinnedBuckets = stringSetPreferencesKey("pinned_bucket_ids")
    val keyFavoriteUris = stringSetPreferencesKey("favorite_media_uris")
    val keyCustomFolderCovers = stringSetPreferencesKey("custom_folder_covers")
    val keyFolderMediaTypeFilter = stringPreferencesKey("folder_media_type_filter")
    val keyGroupFoldersByMediaType = booleanPreferencesKey("group_folders_by_media_type")
    val keyCollapseSystemAudioFolders = booleanPreferencesKey("collapse_system_audio_folders")
    val keyCollapseNestedFolderTrees = booleanPreferencesKey("collapse_nested_folder_trees")
    val keySubfolderGroupingMaxDepth = intPreferencesKey("subfolder_grouping_max_depth")
    val keyFolderDetailSubfolderLayout = stringPreferencesKey("folder_detail_subfolder_layout")
    val keyUserFolderGroups = stringSetPreferencesKey("user_folder_groups")
    val keyNomediaSafTrees = stringSetPreferencesKey("nomedia_saf_tree_uris")

    // Onboarding, Export, Privacy, Local AI & Manual Folder Tags
    val keyHasCompletedSetup = booleanPreferencesKey("has_completed_setup")
    val keyHasCompletedAppCacheThumbPurgeV1 = booleanPreferencesKey("has_completed_app_cache_thumb_purge_v1")
    val keyAiModelSelectionAuto = booleanPreferencesKey("ai_model_selection_auto")
    val keyPreferredAiModels = stringSetPreferencesKey("preferred_ai_models_by_capability")
    val keyAllowMobileDataTransfers = booleanPreferencesKey("allow_mobile_data_transfers")
    val keyAutoTagNewPhotosWhenCharging = booleanPreferencesKey("auto_tag_new_photos_when_charging")
    val keyIdleScreenshotOcrIndexing = booleanPreferencesKey("idle_screenshot_ocr_indexing_enabled")
    val keyAutoStripGpsSerialsOnShare = booleanPreferencesKey("auto_strip_gps_serials_on_share")
    val keyAllowByokCloudAi = booleanPreferencesKey("allow_byok_cloud_ai")
    val keyHardBlockCloudAi = booleanPreferencesKey("hard_block_cloud_ai")
    val keyRequirePrivacyAuth = booleanPreferencesKey("require_privacy_auth")
    val keyCustomExportTreeUri = stringPreferencesKey("custom_export_tree_uri")
    val keyCustomExportDisplayName = stringPreferencesKey("custom_export_display_name")
    val keyExportFilenameTemplate = stringPreferencesKey("export_filename_template")
    val keyExportCollisionRule = stringPreferencesKey("export_collision_rule")
    val keyAutoUploadExportsEnabled = booleanPreferencesKey("auto_upload_exports_enabled")
    val keyAutoUploadTargetServiceId = stringPreferencesKey("auto_upload_target_service_id")
    val keyAutoUploadRemotePath = stringPreferencesKey("auto_upload_remote_path")
    val keyManualFolderTags = stringSetPreferencesKey("manual_folder_tags")

    // Consolidated settings keys
    val keyShowAllFeatures = booleanPreferencesKey("show_all_features")
    val keyHiddenFeatures = stringSetPreferencesKey("hidden_feature_ids")
    val keyDefaultStartDestination = stringPreferencesKey("default_start_destination")
    val keyAppThemeMode = stringPreferencesKey("app_theme_mode")
    val keyDrawerSectionOrder = stringPreferencesKey("drawer_section_order")
    val keyDrawerSubItemOrder = stringPreferencesKey("drawer_sub_item_order")
    val keyExpandedDrawerGroups = stringSetPreferencesKey("expanded_drawer_group_ids")
    val keyProtectedBuckets = stringSetPreferencesKey("protected_bucket_ids")
    val keyRecycleBinEnabled = booleanPreferencesKey("recycle_bin_enabled")
    val keyRecycleBinRetentionDays = intPreferencesKey("recycle_bin_retention_days")
    val keyDefaultVideoCodec = stringPreferencesKey("default_video_codec")
    val keyDefaultAudioCodec = stringPreferencesKey("default_audio_codec")
    val keyDefaultImageFormat = stringPreferencesKey("default_image_format")
    val keyStrictSizeCapDefault = booleanPreferencesKey("strict_size_cap_default")
    val keySaveSmartShareToGallery = booleanPreferencesKey("save_smart_share_to_gallery_default")
    val keyEnableCustomFfmpegConsole = booleanPreferencesKey("enable_custom_ffmpeg_console")
    val keyDefaultPlayerEngine = stringPreferencesKey("default_player_engine")
    val keyAutoPipEnabled = booleanPreferencesKey("auto_pip_enabled")
    val keyBackgroundAudioEnabled = booleanPreferencesKey("background_audio_enabled")
    val keyMidiSoundFontPath = stringPreferencesKey("midi_soundfont_path")
    val keyMidiSoundFontDisplayName = stringPreferencesKey("midi_soundfont_display_name")
    val keyScanExactDuplicates = booleanPreferencesKey("scan_exact_duplicates_default")
    val keyScanSimilarPhotos = booleanPreferencesKey("scan_similar_photos_default")
    val keyScanCorruptFiles = booleanPreferencesKey("scan_corrupt_files_default")
    val keyDeepCorruptDecode = booleanPreferencesKey("deep_corrupt_decode_default")
    val keyDefaultDuplicateStrategy = stringPreferencesKey("default_duplicate_strategy")

    // File Explorer keys
    val keyExplorerOpenTabsRaw = stringPreferencesKey("explorer_open_tabs_raw")
    val keyExplorerHomeTabsRaw = stringPreferencesKey("explorer_home_tabs_raw")
    val keyExplorerActiveTabIndex = intPreferencesKey("explorer_active_tab_index")
    val keyExplorerBookmarksRaw = stringPreferencesKey("explorer_bookmarks_raw")
    val keyExplorerSafMountsRaw = stringPreferencesKey("explorer_saf_mounts_raw")
    val keyExplorerViewMode = stringPreferencesKey("explorer_view_mode")
    val keyExplorerSortField = stringPreferencesKey("explorer_sort_field")
    val keyExplorerSortAscending = booleanPreferencesKey("explorer_sort_ascending")
    val keyExplorerFoldersFirst = booleanPreferencesKey("explorer_folders_first")
    val keyExplorerShowHiddenFiles = booleanPreferencesKey("explorer_show_hidden_files")
    val keyExplorerBackScrollBehavior = stringPreferencesKey("explorer_back_scroll_behavior")
    val keyExplorerRemoteThumbMode = stringPreferencesKey("explorer_remote_thumb_mode")
    /** One-time migration marker: legacy LOCAL_CACHE -> in-folder SHARED_PACK (.1337thumbs.pack v2). */
    val keyExplorerRemoteThumbModeInFolderMigrated = booleanPreferencesKey("explorer_remote_thumb_mode_in_folder_v2")
    val keyThumbnailsRootFolderPath = stringPreferencesKey("thumbnails_root_folder_path")
    val keyExplorerShowThumbnails = booleanPreferencesKey("explorer_show_thumbnails")
    val keyHasMigratedMirroredThumbDbV1 = booleanPreferencesKey("has_migrated_mirrored_thumb_db_v1")
    val keyGenerateHashesWithThumbnails = booleanPreferencesKey("generate_hashes_with_thumbnails")
    val keyThumbHashScopeMode = stringPreferencesKey("thumb_hash_scope_mode")
    val keyThumbHashFullReadThreshold = stringPreferencesKey("thumb_hash_full_read_threshold")
    val keyDefaultSyncUseHashVerification = booleanPreferencesKey("default_sync_use_hash_verification")
    val keyDefaultSyncIgnoreDuplicateHashFiles = booleanPreferencesKey("default_sync_ignore_duplicate_hash_files")
    val keyDefaultSameNameDifferentHashPolicy = stringPreferencesKey("default_same_name_different_hash_policy")

    // Opt-In Privileged Explorer Backends & LAN File Server Host keys
    val keyExplorerEnableShizuku = booleanPreferencesKey("explorer_enable_shizuku")
    val keyExplorerEnableRoot = booleanPreferencesKey("explorer_enable_root")
    val keyLanServerScopedRootPath = stringPreferencesKey("lan_server_scoped_root_path")
    val keyLanServerEnableFtp = booleanPreferencesKey("lan_server_enable_ftp")
    val keyLanServerFtpPort = intPreferencesKey("lan_server_ftp_port")
    val keyLanServerRequireFtpsTls = booleanPreferencesKey("lan_server_require_ftps_tls")
    val keyLanServerEnableWebDav = booleanPreferencesKey("lan_server_enable_webdav")
    val keyLanServerWebDavPort = intPreferencesKey("lan_server_webdav_port")
    val keyLanServerEnableSmb = booleanPreferencesKey("lan_server_enable_smb")
    val keyLanServerSmbPort = intPreferencesKey("lan_server_smb_port")
    val keyLanServerSmbShareName = stringPreferencesKey("lan_server_smb_share_name")
    val keyLanServerReadOnly = booleanPreferencesKey("lan_server_read_only")
    val keyLanServerRequireAuth = booleanPreferencesKey("lan_server_require_auth")
    val keyLanServerAllowAnonymousRead = booleanPreferencesKey("lan_server_allow_anonymous_read")
    val keyLanServerIdleTimeoutMinutes = intPreferencesKey("lan_server_idle_timeout_minutes")
    val keyLanServerRootPortForwarding = booleanPreferencesKey("lan_server_root_port_forwarding")

    // Music Surface & Non-Destructive Visibility Scope keys
    val keyMusicAllowedFolderBuckets = stringSetPreferencesKey("music_allowed_folder_buckets")
    val keyMusicHiddenArtists = stringSetPreferencesKey("music_hidden_artists")
    val keyMusicHiddenAlbums = stringSetPreferencesKey("music_hidden_albums")
    val keyMusicSourceFilter = stringPreferencesKey("music_source_filter")
    val keyMusicSurfaceGroupByGenre = booleanPreferencesKey("music_surface_group_by_genre")
    val keyNavidromeWifiStreamQuality = stringPreferencesKey("navidrome_wifi_stream_quality")
    val keyNavidromeRemoteStreamQuality = stringPreferencesKey("navidrome_remote_stream_quality")
    val keyStreamReadAheadBufferSec = intPreferencesKey("stream_read_ahead_buffer_sec")
    val keyNavidromeOfflineCacheCapGb = intPreferencesKey("navidrome_offline_cache_cap_gb")
    val keyJellyfinRemoteMaxBitrateMbps = intPreferencesKey("jellyfin_remote_max_bitrate_mbps")
    val keyJellyfinRemoteMaxResHeight = intPreferencesKey("jellyfin_remote_max_res_height")
    val keyJellyfinOfflineCacheCapGb = intPreferencesKey("jellyfin_offline_cache_cap_gb")
    val keyAudiobookshelfOfflineCacheCapGb = intPreferencesKey("audiobookshelf_offline_cache_cap_gb")
    val keyPodcastAutoDownloadOnWifi = booleanPreferencesKey("podcast_auto_download_on_wifi")
    val keyPodcastAutoDownloadRequiresCharging = booleanPreferencesKey("podcast_auto_download_requires_charging")
    val keyPodcastPrunePlayedAfterHours = intPreferencesKey("podcast_prune_played_after_hours")
    val keyPodcastRefreshIntervalHours = intPreferencesKey("podcast_refresh_interval_hours")
    val keyRadioHeadsetPauseBehavior = stringPreferencesKey("radio_headset_pause_behavior")
    val keyRadioHideStationLogos = booleanPreferencesKey("radio_hide_station_logos")
    val keyVolumeBoosterBoostPercent = intPreferencesKey("volume_booster_boost_percent")
    val keyVolumeBoosterMaxCapPercent = intPreferencesKey("volume_booster_max_cap_percent")
    val keyVolumeBoosterCurve = stringPreferencesKey("volume_booster_curve")
    val keyVolumeBoosterExternalApps = booleanPreferencesKey("volume_booster_external_apps")
    val keyVolumeBoosterAntiClipEnabled = booleanPreferencesKey("volume_booster_anti_clip_enabled")
    val keyVolumeBoosterAutoResetHeadset = booleanPreferencesKey("volume_booster_auto_reset_headset")
    val keyVolumeBoosterPerOutputMemory = booleanPreferencesKey("volume_booster_per_output_memory")
    val keyVolumeBoosterSavedPerOutputJson = stringPreferencesKey("volume_booster_saved_per_output_json")
    val keyVolumeBoosterSafetyAccepted = booleanPreferencesKey("volume_booster_safety_accepted")
    val keyVolumeBoosterHighCapAccepted = booleanPreferencesKey("volume_booster_high_cap_accepted")
    val keyVolumeBoosterLastNonZeroPercent = intPreferencesKey("volume_booster_last_non_zero_percent")
    val keyVolumeBoosterLevelerMode = stringPreferencesKey("volume_booster_leveler_mode")
    val keyVolumeBoosterLastActiveLevelerMode = stringPreferencesKey("volume_booster_last_active_leveler_mode")
    val keyVolumeBoosterLevelerStrengthPercent = intPreferencesKey("volume_booster_leveler_strength_percent")
    val keyVolumeBoosterVoiceClarityLift = booleanPreferencesKey("volume_booster_voice_clarity_lift")
    val keyVolumeBoosterAutoVideoLeveler = booleanPreferencesKey("volume_booster_auto_video_leveler")
    val keyVolumeBoosterExcludedPackages = stringSetPreferencesKey("volume_booster_excluded_packages")
    val keyOpenedMediaBrightnessMode = stringPreferencesKey("opened_media_brightness_mode")
    val keyOpenedMediaCustomBrightnessPercent = intPreferencesKey("opened_media_custom_brightness_percent")
    val keyRememberedViewerBrightnessPercent = intPreferencesKey("remembered_viewer_brightness_percent")
    val keyVideoHorizontalDragSeekEnabled = booleanPreferencesKey("video_horizontal_drag_seek_enabled")
    val keyAllowVolumeKeyBoostOver100 = booleanPreferencesKey("allow_volume_key_boost_over_100")
    val keyShowVideosInAndroidAuto = booleanPreferencesKey("show_videos_in_android_auto")
    val keyAutoVoiceFocusInCar = booleanPreferencesKey("auto_voice_focus_in_car")
    val keyIncludeUnlockedHiddenInAndroidAuto = booleanPreferencesKey("include_unlocked_hidden_in_android_auto")

    // Full n7player DSP, Playback Transitions, Skin & Headset Mapping keys
    val keyMusicEqUserPresetsJson = stringPreferencesKey("music_eq_user_presets_json")
    val keyMusicDspOutputProfilesJson = stringPreferencesKey("music_dsp_output_profiles_json")
    val keyMusicAutoOutputProfiles = booleanPreferencesKey("music_auto_output_profiles")
    val keyMusicPerBtDeviceProfiles = booleanPreferencesKey("music_per_bt_device_profiles")
    val keyMusicReplayGainMode = stringPreferencesKey("music_replay_gain_mode")
    val keyMusicReplayGainPreventClip = booleanPreferencesKey("music_replay_gain_prevent_clip")
    val keyMusicSoftLimiter = booleanPreferencesKey("music_soft_limiter")
    val keyMusicPeqEnabled = booleanPreferencesKey("music_peq_enabled")
    val keyMusicPeqBandsJson = stringPreferencesKey("music_peq_bands_json")
    val keyMusicPeqPreampDb = stringPreferencesKey("music_peq_preamp_db")
    val keyMusicBs2bPreset = stringPreferencesKey("music_bs2b_preset")
    val keyMusicBs2bCutoffHz = intPreferencesKey("music_bs2b_cutoff_hz")
    val keyMusicBs2bFeedDb = stringPreferencesKey("music_bs2b_feed_db")
    val keyBitPerfectUsbDac = booleanPreferencesKey("bit_perfect_usb_dac")
    val keyMusicCrossfadeSeconds = intPreferencesKey("music_crossfade_seconds")
    val keyMusicSmoothFade = booleanPreferencesKey("music_smooth_pause_resume_fade")
    val keyMusicPlayerSkin = stringPreferencesKey("music_player_skin")
    val keyMusicVisualizerStyle = stringPreferencesKey("music_visualizer_style")
    val keyAudiobookSmartRewindMode = stringPreferencesKey("audiobook_smart_rewind_mode")
    val keyAudiobookSleepTimerDefaultPreset = stringPreferencesKey("audiobook_sleep_timer_default_preset")
    val keyAudiobookSleepFadeOutEnabled = booleanPreferencesKey("audiobook_sleep_fade_out_enabled")
    val keyAudiobookSleepChimeEnabled = booleanPreferencesKey("audiobook_sleep_chime_enabled")
    val keyAudiobookShakeToExtendEnabled = booleanPreferencesKey("audiobook_shake_to_extend_enabled")
    val keyAudiobookShakeSensitivity = stringPreferencesKey("audiobook_shake_sensitivity")
    val keyAudiobookFaceDownPauseEnabled = booleanPreferencesKey("audiobook_face_down_pause_enabled")
    val keyAudiobookFaceDownAutoResumeEnabled = booleanPreferencesKey("audiobook_face_down_auto_resume_enabled")
    val keySkipSilenceThresholdMode = stringPreferencesKey("skip_silence_threshold_mode")
    val keyDefaultSyncConflictPolicy = stringPreferencesKey("default_sync_conflict_policy")
    val keyTransferHistoryRetentionDays = intPreferencesKey("transfer_history_retention_days")
    val keySaveTransferConversionHistory = booleanPreferencesKey("save_transfer_conversion_history")
    val keyExcludePrivateHiddenFromHistory = booleanPreferencesKey("exclude_private_hidden_from_history")
    val keyRemoteAiReadTimeoutSec = intPreferencesKey("remote_ai_read_timeout_sec")
    val keyRemoteAiTierPreference = stringPreferencesKey("remote_ai_tier_preference")
    val keyMusicHeadsetDouble = stringPreferencesKey("music_headset_double_action")
    val keyMusicHeadsetTriple = stringPreferencesKey("music_headset_triple_action")
    val keyMusicHeadsetLong = stringPreferencesKey("music_headset_long_action")

    // Document, Comic & EPUB Reader Preference keys
    val keyPdfColorTheme = stringPreferencesKey("pdf_color_theme")
    val keyComicReadingMode = stringPreferencesKey("comic_reading_mode")
    val keyComicTrimWhitespace = booleanPreferencesKey("comic_trim_whitespace")
    val keyEpubTheme = stringPreferencesKey("epub_theme")
    val keyEpubFontFamily = stringPreferencesKey("epub_font_family")
    val keyEpubFontSizeSp = intPreferencesKey("epub_font_size_sp")
    val keyEpubLineHeightPct = intPreferencesKey("epub_line_height_pct")
    val keyEpubMarginDp = intPreferencesKey("epub_margin_dp")

    // Scoped Folder Eligibility & Unattended PQ Auto-Backup keys
    val keyEligibleFoldersOnlyScopes = stringSetPreferencesKey("eligible_folders_only_scopes")
    val keyProCameraPresetsJson = stringPreferencesKey("pro_camera_presets_json")
    val keyPhotoScanStickyDateIso = stringPreferencesKey("photo_scan_sticky_date_iso")
    val keyUnattendedPqPubKeyBase64 = stringPreferencesKey("unattended_pq_pub_key_b64")
    val keyUnattendedPqKeyIdHex = stringPreferencesKey("unattended_pq_key_id_hex")
    val keyUnattendedPqKeyCreatedAtMs = longPreferencesKey("unattended_pq_key_created_ms")
    val keyUnattendedAutoBackupIntervalHours = intPreferencesKey("unattended_autobackup_interval_hrs")
    val keyUnattendedAutoBackupTreeUri = stringPreferencesKey("unattended_autobackup_tree_uri")
    val keyUnattendedAutoBackupFolderLabel = stringPreferencesKey("unattended_autobackup_folder_label")
    val keyUnattendedAutoBackupIncludeCreds = booleanPreferencesKey("unattended_autobackup_include_creds")
    val keyUnattendedAutoBackupLastRunAtMs = longPreferencesKey("unattended_autobackup_last_run_ms")

    // Cryptomator, Rename Presets & External Automation keys
    val keyCryptomatorBookmarksRaw = stringPreferencesKey("cryptomator_bookmarks_raw")
    val keyRenamePresetsRaw = stringPreferencesKey("explorer_rename_presets_raw")
    val keyExternalAutomationEnabled = booleanPreferencesKey("external_automation_enabled")
    val keyAutomationAllowSyncPair = booleanPreferencesKey("automation_allow_sync_pair")
    val keyAutomationAllowAiWorkflow = booleanPreferencesKey("automation_allow_ai_workflow")
    val keyAutomationAllowLocalServer = booleanPreferencesKey("automation_allow_local_server")
}

internal object AppSettingsPrefsCodec {
        const val TAG_DELIMITER = "\u001F"

        fun resolveRestoredHiddenFeatures(
            restoredHidden: Set<String>,
            restoredShowAllFeatures: Boolean
        ): Set<String> = if (restoredShowAllFeatures) emptySet() else restoredHidden
        const val ORDER_DELIMITER = "\u001E"
        const val SUB_ORDER_ITEM_DELIMITER = ","

        fun serializeOrderedList(entries: List<String>): String {
            return entries.asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(ORDER_DELIMITER)
        }

        fun parseOrderedList(raw: String?): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(ORDER_DELIMITER)
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        }

        fun serializeSubItemOrders(map: Map<String, List<String>>): String {
            return map.entries.asSequence()
                .mapNotNull { (groupId, itemIds) ->
                    val cleanGroup = groupId.trim()
                    val cleanItems = itemIds.asSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .toList()
                    if (cleanGroup.isEmpty() || cleanItems.isEmpty()) {
                        null
                    } else {
                        "$cleanGroup$TAG_DELIMITER${cleanItems.joinToString(SUB_ORDER_ITEM_DELIMITER)}"
                    }
                }
                .joinToString(ORDER_DELIMITER)
        }

        fun parseSubItemOrders(raw: String?): Map<String, List<String>> {
            if (raw.isNullOrBlank()) return emptyMap()
            return buildMap {
                raw.split(ORDER_DELIMITER).forEach { entry ->
                    val sep = entry.indexOf(TAG_DELIMITER)
                    if (sep > 0 && sep < entry.length - 1) {
                        val groupId = entry.substring(0, sep).trim()
                        val itemIds = entry.substring(sep + 1)
                            .split(SUB_ORDER_ITEM_DELIMITER)
                            .asSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                            .toList()
                        if (groupId.isNotEmpty() && itemIds.isNotEmpty()) {
                            put(groupId, itemIds)
                        }
                    }
                }
            }
        }

        fun parseManualFolderTagSets(entries: Set<String>): Map<String, Set<FolderMediaTag>> {
            return buildMap {
                entries.forEach { raw ->
                    val sep = raw.lastIndexOf(TAG_DELIMITER)
                    if (sep > 0 && sep < raw.length - 1) {
                        val bucketId = raw.substring(0, sep)
                        val tagTokens = raw.substring(sep + 1).split(',')
                        val parsedTags = tagTokens
                            .mapNotNull { token -> runCatching { FolderMediaTag.valueOf(token.trim()) }.getOrNull() }
                            .toCollection(LinkedHashSet())
                        if (parsedTags.isNotEmpty()) {
                            put(bucketId, parsedTags)
                        }
                    }
                }
            }
        }

        fun serializeManualFolderTagSets(map: Map<String, Set<FolderMediaTag>>): Set<String> {
            return map.entries
                .filter { it.value.isNotEmpty() }
                .mapTo(LinkedHashSet()) { (bucketId, tags) ->
                    "$bucketId$TAG_DELIMITER${tags.joinToString(",") { it.name }}"
                }
        }

        fun parseManualFolderTags(entries: Set<String>): Map<String, FolderMediaTag> {
            return AppSettingsPrefsCodec.parseManualFolderTagSets(entries).mapValues {
                FolderMediaClassifier.resolvePrimaryTag(it.value)
            }
        }

        fun serializeManualFolderTags(map: Map<String, FolderMediaTag>): Set<String> {
            return AppSettingsPrefsCodec.serializeManualFolderTagSets(map.mapValues { setOf(it.value) })
        }

        fun parseKeyValueMap(entries: Set<String>): Map<String, String> {
            return buildMap {
                entries.forEach { raw ->
                    val sep = raw.indexOf(TAG_DELIMITER)
                    if (sep > 0 && sep < raw.length - 1) {
                        put(raw.substring(0, sep), raw.substring(sep + 1))
                    }
                }
            }
        }

        fun serializeKeyValueMap(map: Map<String, String>): Set<String> {
            return map.entries.mapTo(LinkedHashSet()) { (k, v) -> "$k$TAG_DELIMITER$v" }
        }

        fun mergeDelimitedByFirstField(existingRaw: String, incomingRaw: String): String {
            val map = LinkedHashMap<String, String>()
            existingRaw.lineSequence()
                .filter { it.isNotBlank() }
                .forEach { line ->
                    val id = line.substringBefore(TAG_DELIMITER)
                    if (id.isNotBlank()) map[id] = line
                }
            incomingRaw.lineSequence()
                .filter { it.isNotBlank() }
                .forEach { line ->
                    val id = line.substringBefore(TAG_DELIMITER)
                    if (id.isNotBlank()) map[id] = line
                }
            return map.values.joinToString("\n")
        }

    fun mapPreferences(prefs: Preferences): AppSettings {
        val parsedTagSets = AppSettingsPrefsCodec.parseManualFolderTagSets(prefs[AppSettingsKeys.keyManualFolderTags].orEmpty())
        val parsedCovers = AppSettingsPrefsCodec.parseKeyValueMap(prefs[AppSettingsKeys.keyCustomFolderCovers].orEmpty())
        val folderTypeFilter = prefs[AppSettingsKeys.keyFolderMediaTypeFilter]
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { FolderMediaTag.valueOf(it) }.getOrNull() }

        return AppSettings(
            hasCompletedSetup = prefs[AppSettingsKeys.keyHasCompletedSetup] ?: false,
            hasCompletedAppCacheThumbPurgeV1 = prefs[AppSettingsKeys.keyHasCompletedAppCacheThumbPurgeV1] ?: false,
            aiModelSelectionAuto = prefs[AppSettingsKeys.keyAiModelSelectionAuto] ?: true,
            preferredAiModelsByCapability = AppSettingsPrefsCodec.parseKeyValueMap(prefs[AppSettingsKeys.keyPreferredAiModels].orEmpty()),
            allowMobileDataTransfers = prefs[AppSettingsKeys.keyAllowMobileDataTransfers] ?: true,
            autoTagNewPhotosWhenCharging = prefs[AppSettingsKeys.keyAutoTagNewPhotosWhenCharging] ?: false,
            idleScreenshotOcrIndexingEnabled = prefs[AppSettingsKeys.keyIdleScreenshotOcrIndexing] ?: false,
            autoStripGpsSerialsOnShare = prefs[AppSettingsKeys.keyAutoStripGpsSerialsOnShare] ?: false,
            allowByokCloudAi = prefs[AppSettingsKeys.keyAllowByokCloudAi] ?: false,
            hardBlockCloudAi = prefs[AppSettingsKeys.keyHardBlockCloudAi] ?: false,
            showAllFeatures = prefs[AppSettingsKeys.keyShowAllFeatures] ?: true,
            hiddenFeatureIds = DrawerDestinationRegistry.migrateHiddenFeatureIds(prefs[AppSettingsKeys.keyHiddenFeatures] ?: emptySet()),
            defaultStartDestination = DrawerDestinationRegistry.migrateStartDestination(
                prefs[AppSettingsKeys.keyDefaultStartDestination]
                    ?.takeIf { it.isNotBlank() }
                    ?: AppSettings.DEFAULT_START_DESTINATION
            ),
            appThemeMode = AppThemeMode.fromStored(prefs[AppSettingsKeys.keyAppThemeMode]),
            drawerSectionOrder = DrawerDestinationRegistry.migrateDrawerSectionOrder(
                AppSettingsPrefsCodec.parseOrderedList(prefs[AppSettingsKeys.keyDrawerSectionOrder])
            ),
            drawerSubItemOrder = AppSettingsPrefsCodec.parseSubItemOrders(prefs[AppSettingsKeys.keyDrawerSubItemOrder]),
            expandedDrawerGroupIds = prefs[AppSettingsKeys.keyExpandedDrawerGroups]
                ?: AppSettings.DEFAULT_EXPANDED_DRAWER_GROUPS,
            galleryViewMode = prefs[AppSettingsKeys.keyViewMode]?.let { runCatching { GalleryViewMode.valueOf(it) }.getOrNull() }
                ?: GalleryViewMode.FOLDERS,
            showHiddenFolders = false,
            hiddenFoldersAutoHidePolicy = HiddenFoldersAutoHidePolicy.fromStored(
                prefs[AppSettingsKeys.keyHiddenFoldersAutoHidePolicy]
            ),
            lanGalleryVisibilityPolicy = LanGalleryVisibilityPolicy.fromStored(
                prefs[AppSettingsKeys.keyLanGalleryVisibilityPolicy]
            ),
            showUnlockedLanFolders = prefs[AppSettingsKeys.keyShowUnlockedLanFolders] ?: true,
            videoControlsAutoHideSeconds = (prefs[AppSettingsKeys.keyVideoControlsAutoHideSeconds]
                ?: AppSettings.DEFAULT_VIDEO_CONTROLS_AUTO_HIDE_SECONDS).coerceIn(0, 60),
            openedMediaBrightnessMode = OpenedMediaBrightnessMode.fromStored(
                prefs[AppSettingsKeys.keyOpenedMediaBrightnessMode]
            ),
            openedMediaCustomBrightnessPercent = (prefs[AppSettingsKeys.keyOpenedMediaCustomBrightnessPercent] ?: 100)
                .coerceIn(5, 100),
            rememberedViewerBrightnessPercent = (prefs[AppSettingsKeys.keyRememberedViewerBrightnessPercent] ?: -1)
                .let { if (it < 0) -1 else it.coerceIn(5, 100) },
            videoHorizontalDragSeekEnabled = prefs[AppSettingsKeys.keyVideoHorizontalDragSeekEnabled] ?: true,
            allowVolumeKeyBoostOver100 = prefs[AppSettingsKeys.keyAllowVolumeKeyBoostOver100] ?: false,
            requirePrivacyAuth = prefs[AppSettingsKeys.keyRequirePrivacyAuth] ?: false,
            filterMode = prefs[AppSettingsKeys.keyFilterMode]?.let { runCatching { FolderFilterMode.valueOf(it) }.getOrNull() }
                ?: FolderFilterMode.EXCLUDE_MODE,
            excludedBucketIds = prefs[AppSettingsKeys.keyExcludedBuckets] ?: emptySet(),
            includedBucketIds = prefs[AppSettingsKeys.keyIncludedBuckets] ?: emptySet(),
            protectedBucketIds = prefs[AppSettingsKeys.keyProtectedBuckets] ?: emptySet(),
            pinnedBucketIds = prefs[AppSettingsKeys.keyPinnedBuckets] ?: emptySet(),
            favoriteUris = prefs[AppSettingsKeys.keyFavoriteUris] ?: emptySet(),
            customFolderCovers = parsedCovers,
            folderMediaTypeFilter = folderTypeFilter,
            groupFoldersByMediaType = prefs[AppSettingsKeys.keyGroupFoldersByMediaType] ?: false,
            collapseSystemAudioFolders = prefs[AppSettingsKeys.keyCollapseSystemAudioFolders] ?: true,
            collapseNestedFolderTrees = prefs[AppSettingsKeys.keyCollapseNestedFolderTrees] ?: false,
            subfolderGroupingMaxDepth = (prefs[AppSettingsKeys.keySubfolderGroupingMaxDepth]
                ?: AppSettings.DEFAULT_SUBFOLDER_GROUPING_MAX_DEPTH)
                .coerceIn(AppSettings.MIN_SUBFOLDER_GROUPING_DEPTH, AppSettings.MAX_SUBFOLDER_GROUPING_DEPTH),
            folderDetailSubfolderLayout = FolderDetailSubfolderLayout.fromStored(
                prefs[AppSettingsKeys.keyFolderDetailSubfolderLayout]
            ),
            userFolderGroups = prefs[AppSettingsKeys.keyUserFolderGroups] ?: emptySet(),
            nomediaSafTreeUris = prefs[AppSettingsKeys.keyNomediaSafTrees] ?: emptySet(),
            manualFolderTagSets = parsedTagSets,
            manualFolderTags = parsedTagSets.mapValues { FolderMediaClassifier.resolvePrimaryTag(it.value) },
            folderGridColumns = GalleryGridSizing.clampFolderColumns(
                prefs[AppSettingsKeys.keyFolderGridColumns] ?: GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS
            ),
            mediaGridColumns = GalleryGridSizing.clampMediaColumns(
                prefs[AppSettingsKeys.keyMediaGridColumns] ?: prefs[AppSettingsKeys.keyGridColumns] ?: GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS
            ),
            gridColumns = GalleryGridSizing.clampMediaColumns(
                prefs[AppSettingsKeys.keyMediaGridColumns] ?: prefs[AppSettingsKeys.keyGridColumns] ?: GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS
            ),
            thumbnailFitMode = prefs[AppSettingsKeys.keyThumbnailFitMode]
                ?.let { runCatching { ThumbnailFitMode.valueOf(it) }.getOrNull() }
                ?: ThumbnailFitMode.SQUARED_CROP,
            sortOption = prefs[AppSettingsKeys.keySortOption]?.let { runCatching { GallerySortOption.valueOf(it) }.getOrNull() }
                ?: GallerySortOption.DATE_DESC,
            recycleBinEnabled = prefs[AppSettingsKeys.keyRecycleBinEnabled] ?: true,
            recycleBinRetentionDays = (prefs[AppSettingsKeys.keyRecycleBinRetentionDays] ?: 30).coerceIn(7, 30),
            customExportTreeUri = prefs[AppSettingsKeys.keyCustomExportTreeUri]?.takeIf { it.isNotBlank() },
            customExportDisplayName = prefs[AppSettingsKeys.keyCustomExportDisplayName]?.takeIf { it.isNotBlank() },
            exportFilenameTemplate = prefs[AppSettingsKeys.keyExportFilenameTemplate]
                ?.takeIf { it.isNotBlank() }
                ?: AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE,
            exportCollisionRule = prefs[AppSettingsKeys.keyExportCollisionRule]
                ?.let { runCatching { ExportCollisionRule.valueOf(it) }.getOrNull() }
                ?: ExportCollisionRule.AUTO_INCREMENT,
            autoUploadExportsEnabled = prefs[AppSettingsKeys.keyAutoUploadExportsEnabled] ?: false,
            autoUploadTargetServiceId = prefs[AppSettingsKeys.keyAutoUploadTargetServiceId]?.takeIf { it.isNotBlank() },
            autoUploadRemotePath = prefs[AppSettingsKeys.keyAutoUploadRemotePath].orEmpty(),
            defaultVideoCodec = prefs[AppSettingsKeys.keyDefaultVideoCodec]?.let { runCatching { VideoCodecOption.valueOf(it) }.getOrNull() }
                ?: VideoCodecOption.H264,
            defaultAudioCodec = prefs[AppSettingsKeys.keyDefaultAudioCodec]?.let { runCatching { AudioCodecOption.valueOf(it) }.getOrNull() }
                ?: AudioCodecOption.AAC,
            defaultImageFormat = prefs[AppSettingsKeys.keyDefaultImageFormat]?.let { runCatching { ImageOutputFormat.valueOf(it) }.getOrNull() }
                ?: ImageOutputFormat.JPEG,
            strictSizeCapDefault = prefs[AppSettingsKeys.keyStrictSizeCapDefault] ?: false,
            saveSmartShareToGalleryDefault = prefs[AppSettingsKeys.keySaveSmartShareToGallery] ?: false,
            enableCustomFfmpegConsole = prefs[AppSettingsKeys.keyEnableCustomFfmpegConsole] ?: false,
            defaultPlayerEngine = prefs[AppSettingsKeys.keyDefaultPlayerEngine]?.let { runCatching { PlayerEnginePreference.valueOf(it) }.getOrNull() }
                ?: PlayerEnginePreference.AUTO,
            autoPipEnabled = prefs[AppSettingsKeys.keyAutoPipEnabled] ?: true,
            backgroundAudioEnabled = prefs[AppSettingsKeys.keyBackgroundAudioEnabled] ?: true,
            midiSoundFontPath = prefs[AppSettingsKeys.keyMidiSoundFontPath]?.takeIf { it.isNotBlank() },
            midiSoundFontDisplayName = prefs[AppSettingsKeys.keyMidiSoundFontDisplayName]?.takeIf { it.isNotBlank() },
            scanExactDuplicatesDefault = prefs[AppSettingsKeys.keyScanExactDuplicates] ?: true,
            scanSimilarPhotosDefault = prefs[AppSettingsKeys.keyScanSimilarPhotos] ?: true,
            scanCorruptFilesDefault = prefs[AppSettingsKeys.keyScanCorruptFiles] ?: true,
            deepCorruptDecodeDefault = prefs[AppSettingsKeys.keyDeepCorruptDecode] ?: false,
            defaultDuplicateStrategy = prefs[AppSettingsKeys.keyDefaultDuplicateStrategy]
                ?.let { runCatching { DuplicateSelectionStrategy.valueOf(it) }.getOrNull() }
                ?: DuplicateSelectionStrategy.KEEP_HIGHEST_QUALITY,
            explorerOpenTabsRaw = prefs[AppSettingsKeys.keyExplorerOpenTabsRaw].orEmpty(),
            explorerHomeTabsRaw = prefs[AppSettingsKeys.keyExplorerHomeTabsRaw].orEmpty(),
            explorerActiveTabIndex = (prefs[AppSettingsKeys.keyExplorerActiveTabIndex] ?: 0).coerceAtLeast(0),
            explorerBookmarksRaw = prefs[AppSettingsKeys.keyExplorerBookmarksRaw].orEmpty(),
            explorerSafMountsRaw = prefs[AppSettingsKeys.keyExplorerSafMountsRaw].orEmpty(),
            explorerViewMode = prefs[AppSettingsKeys.keyExplorerViewMode]?.takeIf { it.isNotBlank() } ?: "COMPACT_LIST",
            explorerSortField = prefs[AppSettingsKeys.keyExplorerSortField]?.takeIf { it.isNotBlank() } ?: "NATURAL_NUMERIC",
            explorerSortAscending = prefs[AppSettingsKeys.keyExplorerSortAscending] ?: true,
            explorerFoldersFirst = prefs[AppSettingsKeys.keyExplorerFoldersFirst] ?: true,
            explorerShowHiddenFiles = prefs[AppSettingsKeys.keyExplorerShowHiddenFiles] ?: false,
            explorerBackScrollBehavior = ExplorerBackScrollBehavior.fromStored(
                prefs[AppSettingsKeys.keyExplorerBackScrollBehavior]
            ),
            explorerRemoteThumbMode = run {
                val rawMode = prefs[AppSettingsKeys.keyExplorerRemoteThumbMode]
                val migrated = prefs[AppSettingsKeys.keyHasMigratedMirroredThumbDbV1] == true
                if (!migrated && (rawMode == null || rawMode.isBlank() ||
                        rawMode.trim().equals("LOCAL_CACHE", ignoreCase = true) ||
                        rawMode.trim().equals("OFF", ignoreCase = true))
                ) {
                    "SHARED_PACK"
                } else {
                    rawMode ?: "SHARED_PACK"
                }
            },
            thumbnailsRootFolderPath = prefs[AppSettingsKeys.keyThumbnailsRootFolderPath]
                ?.trim()?.takeIf { it.isNotBlank() }
                ?: AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH,
            explorerShowThumbnails = if (prefs[AppSettingsKeys.keyHasMigratedMirroredThumbDbV1] != true) {
                true
            } else {
                prefs[AppSettingsKeys.keyExplorerShowThumbnails] ?: true
            },
            hasMigratedMirroredThumbDbV1 = prefs[AppSettingsKeys.keyHasMigratedMirroredThumbDbV1] ?: false,
            generateHashesWithThumbnails = prefs[AppSettingsKeys.keyGenerateHashesWithThumbnails] ?: false,
            thumbHashScopeMode = com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode.fromStored(
                prefs[AppSettingsKeys.keyThumbHashScopeMode]
            ),
            thumbHashFullReadThreshold = com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold.fromStored(
                prefs[AppSettingsKeys.keyThumbHashFullReadThreshold]
            ),
            defaultSyncUseHashVerification = prefs[AppSettingsKeys.keyDefaultSyncUseHashVerification] ?: true,
            defaultSyncIgnoreDuplicateHashFiles = prefs[AppSettingsKeys.keyDefaultSyncIgnoreDuplicateHashFiles] ?: true,
            defaultSameNameDifferentHashPolicy = prefs[AppSettingsKeys.keyDefaultSameNameDifferentHashPolicy]
                ?.takeIf { it.isNotBlank() } ?: "ASK_ON_MANUAL_RENAME_BACKGROUND",
            explorerEnableShizuku = prefs[AppSettingsKeys.keyExplorerEnableShizuku] ?: false,
            explorerEnableRoot = prefs[AppSettingsKeys.keyExplorerEnableRoot] ?: false,
            cryptomatorBookmarksRaw = prefs[AppSettingsKeys.keyCryptomatorBookmarksRaw].orEmpty(),
            renamePresetsRaw = prefs[AppSettingsKeys.keyRenamePresetsRaw].orEmpty(),
            externalAutomationEnabled = prefs[AppSettingsKeys.keyExternalAutomationEnabled] ?: false,
            automationAllowSyncPair = prefs[AppSettingsKeys.keyAutomationAllowSyncPair] ?: true,
            automationAllowAiWorkflow = prefs[AppSettingsKeys.keyAutomationAllowAiWorkflow] ?: true,
            automationAllowLocalServer = prefs[AppSettingsKeys.keyAutomationAllowLocalServer] ?: true,
            lanServerScopedRootPath = prefs[AppSettingsKeys.keyLanServerScopedRootPath].orEmpty(),
            lanServerEnableFtp = prefs[AppSettingsKeys.keyLanServerEnableFtp] ?: true,
            lanServerFtpPort = (prefs[AppSettingsKeys.keyLanServerFtpPort] ?: 2121).coerceIn(1024, 65535),
            lanServerRequireFtpsTls = prefs[AppSettingsKeys.keyLanServerRequireFtpsTls] ?: false,
            lanServerEnableWebDav = prefs[AppSettingsKeys.keyLanServerEnableWebDav] ?: true,
            lanServerWebDavPort = (prefs[AppSettingsKeys.keyLanServerWebDavPort] ?: 8080).coerceIn(1024, 65535),
            lanServerEnableSmb = prefs[AppSettingsKeys.keyLanServerEnableSmb] ?: true,
            lanServerSmbPort = (prefs[AppSettingsKeys.keyLanServerSmbPort] ?: 4445).coerceIn(1024, 65535),
            lanServerSmbShareName = prefs[AppSettingsKeys.keyLanServerSmbShareName]
                ?.takeIf { it.isNotBlank() }
                ?: "Suite1337",
            lanServerReadOnly = prefs[AppSettingsKeys.keyLanServerReadOnly] ?: true,
            lanServerRequireAuth = prefs[AppSettingsKeys.keyLanServerRequireAuth] ?: true,
            lanServerAllowAnonymousRead = prefs[AppSettingsKeys.keyLanServerAllowAnonymousRead] ?: false,
            lanServerIdleTimeoutMinutes = (prefs[AppSettingsKeys.keyLanServerIdleTimeoutMinutes] ?: 15).coerceIn(0, 240),
            lanServerRootPortForwarding = prefs[AppSettingsKeys.keyLanServerRootPortForwarding] ?: false,
            musicAllowedFolderBuckets = prefs[AppSettingsKeys.keyMusicAllowedFolderBuckets] ?: emptySet(),
            musicHiddenArtists = prefs[AppSettingsKeys.keyMusicHiddenArtists] ?: emptySet(),
            musicHiddenAlbums = prefs[AppSettingsKeys.keyMusicHiddenAlbums] ?: emptySet(),
            musicSourceFilter = prefs[AppSettingsKeys.keyMusicSourceFilter]?.takeIf { it.isNotBlank() }
                ?: AppSettings.DEFAULT_MUSIC_SOURCE_FILTER,
            musicSurfaceGroupByGenre = prefs[AppSettingsKeys.keyMusicSurfaceGroupByGenre] ?: false,
            navidromeWifiStreamQuality = prefs[AppSettingsKeys.keyNavidromeWifiStreamQuality]
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_NAVIDROME_WIFI_QUALITY,
            navidromeRemoteStreamQuality = prefs[AppSettingsKeys.keyNavidromeRemoteStreamQuality]
                ?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_NAVIDROME_REMOTE_QUALITY,
            streamReadAheadBufferSec = (prefs[AppSettingsKeys.keyStreamReadAheadBufferSec]
                ?: AppSettings.DEFAULT_STREAM_READ_AHEAD_BUFFER_SEC).coerceIn(5, 180),
            navidromeOfflineCacheCapGb = (prefs[AppSettingsKeys.keyNavidromeOfflineCacheCapGb]
                ?: AppSettings.DEFAULT_NAVIDROME_CACHE_CAP_GB).coerceIn(1, 100),
            jellyfinRemoteMaxBitrateMbps = (prefs[AppSettingsKeys.keyJellyfinRemoteMaxBitrateMbps]
                ?: AppSettings.DEFAULT_JELLYFIN_REMOTE_MAX_BITRATE_MBPS).coerceIn(1, 120),
            jellyfinRemoteMaxResolutionHeight = (prefs[AppSettingsKeys.keyJellyfinRemoteMaxResHeight]
                ?: AppSettings.DEFAULT_JELLYFIN_REMOTE_MAX_RES_HEIGHT).coerceIn(360, 2160),
            jellyfinOfflineCacheCapGb = (prefs[AppSettingsKeys.keyJellyfinOfflineCacheCapGb]
                ?: AppSettings.DEFAULT_JELLYFIN_CACHE_CAP_GB).coerceIn(1, 200),
            audiobookshelfOfflineCacheCapGb = (prefs[AppSettingsKeys.keyAudiobookshelfOfflineCacheCapGb]
                ?: AppSettings.DEFAULT_AUDIOBOOKSHELF_CACHE_CAP_GB).coerceIn(1, 200),
            podcastAutoDownloadOnWifi = prefs[AppSettingsKeys.keyPodcastAutoDownloadOnWifi] ?: false,
            podcastAutoDownloadRequiresCharging = prefs[AppSettingsKeys.keyPodcastAutoDownloadRequiresCharging] ?: false,
            podcastPrunePlayedAfterHours = prefs[AppSettingsKeys.keyPodcastPrunePlayedAfterHours]
                ?: AppSettings.DEFAULT_PODCAST_PRUNE_HOURS,
            podcastRefreshIntervalHours = (prefs[AppSettingsKeys.keyPodcastRefreshIntervalHours]
                ?: AppSettings.DEFAULT_PODCAST_REFRESH_HOURS).coerceIn(0, 24),
            radioHeadsetPauseBehavior = RadioHeadsetPauseBehavior.fromStored(
                prefs[AppSettingsKeys.keyRadioHeadsetPauseBehavior]
            ),
            radioHideStationLogos = prefs[AppSettingsKeys.keyRadioHideStationLogos] ?: false,
            volumeBoosterBoostPercent = (prefs[AppSettingsKeys.keyVolumeBoosterBoostPercent] ?: 0).coerceIn(0, 100),
            volumeBoosterMaxCapPercent = (prefs[AppSettingsKeys.keyVolumeBoosterMaxCapPercent] ?: 60).coerceIn(10, 100),
            volumeBoosterCurve = prefs[AppSettingsKeys.keyVolumeBoosterCurve]?.takeIf { it.isNotBlank() } ?: "LINEAR_DB",
            volumeBoosterExternalApps = prefs[AppSettingsKeys.keyVolumeBoosterExternalApps] ?: false,
            volumeBoosterAntiClipEnabled = prefs[AppSettingsKeys.keyVolumeBoosterAntiClipEnabled] ?: true,
            volumeBoosterAutoResetHeadset = prefs[AppSettingsKeys.keyVolumeBoosterAutoResetHeadset] ?: true,
            volumeBoosterPerOutputMemory = prefs[AppSettingsKeys.keyVolumeBoosterPerOutputMemory] ?: false,
            volumeBoosterSavedPerOutputJson = prefs[AppSettingsKeys.keyVolumeBoosterSavedPerOutputJson]?.takeIf { it.isNotBlank() } ?: "{}",
            volumeBoosterSafetyAccepted = prefs[AppSettingsKeys.keyVolumeBoosterSafetyAccepted] ?: false,
            volumeBoosterHighCapAccepted = prefs[AppSettingsKeys.keyVolumeBoosterHighCapAccepted] ?: false,
            volumeBoosterLastNonZeroPercent = (prefs[AppSettingsKeys.keyVolumeBoosterLastNonZeroPercent] ?: 25).coerceIn(1, 100),
            volumeBoosterLevelerMode = prefs[AppSettingsKeys.keyVolumeBoosterLevelerMode]?.takeIf { it.isNotBlank() } ?: "OFF",
            volumeBoosterLastActiveLevelerMode = prefs[AppSettingsKeys.keyVolumeBoosterLastActiveLevelerMode]?.takeIf { it.isNotBlank() } ?: "MOVIE_NIGHT",
            volumeBoosterLevelerStrengthPercent = (prefs[AppSettingsKeys.keyVolumeBoosterLevelerStrengthPercent] ?: 70).coerceIn(25, 100),
            volumeBoosterVoiceClarityLift = prefs[AppSettingsKeys.keyVolumeBoosterVoiceClarityLift] ?: true,
            volumeBoosterAutoVideoLeveler = prefs[AppSettingsKeys.keyVolumeBoosterAutoVideoLeveler] ?: false,
            volumeBoosterExcludedPackages = prefs[AppSettingsKeys.keyVolumeBoosterExcludedPackages]
                ?.mapNotNull { it.trim().lowercase(java.util.Locale.US).takeIf { p -> p.isNotEmpty() } }
                ?.toSet()
                .orEmpty(),
            showVideosInAndroidAuto = prefs[AppSettingsKeys.keyShowVideosInAndroidAuto] ?: true,
            autoVoiceFocusInCar = prefs[AppSettingsKeys.keyAutoVoiceFocusInCar] ?: false,
            includeUnlockedHiddenInAndroidAuto = prefs[AppSettingsKeys.keyIncludeUnlockedHiddenInAndroidAuto] ?: false,
            musicEqUserPresetsJson = prefs[AppSettingsKeys.keyMusicEqUserPresetsJson]?.takeIf { it.isNotBlank() } ?: "[]",
            musicDspOutputProfilesJson = prefs[AppSettingsKeys.keyMusicDspOutputProfilesJson]?.takeIf { it.isNotBlank() } ?: "{}",
            musicAutoOutputProfilesEnabled = prefs[AppSettingsKeys.keyMusicAutoOutputProfiles] ?: false,
            musicPerBtDeviceProfiles = prefs[AppSettingsKeys.keyMusicPerBtDeviceProfiles] ?: true,
            musicReplayGainMode = prefs[AppSettingsKeys.keyMusicReplayGainMode]?.takeIf { it.isNotBlank() } ?: "OFF",
            musicReplayGainPreventClipping = prefs[AppSettingsKeys.keyMusicReplayGainPreventClip] ?: true,
            musicSoftLimiterEnabled = prefs[AppSettingsKeys.keyMusicSoftLimiter] ?: true,
            musicPeqEnabled = prefs[AppSettingsKeys.keyMusicPeqEnabled] ?: false,
            musicPeqBandsJson = prefs[AppSettingsKeys.keyMusicPeqBandsJson]?.takeIf { it.isNotBlank() } ?: "[]",
            musicPeqPreampDb = prefs[AppSettingsKeys.keyMusicPeqPreampDb]?.toFloatOrNull()?.coerceIn(-24f, 24f) ?: 0f,
            musicBs2bPreset = prefs[AppSettingsKeys.keyMusicBs2bPreset]?.takeIf { it.isNotBlank() } ?: "OFF",
            musicBs2bCutoffHz = (prefs[AppSettingsKeys.keyMusicBs2bCutoffHz] ?: 700).coerceIn(300, 2000),
            musicBs2bFeedDb = prefs[AppSettingsKeys.keyMusicBs2bFeedDb]?.toFloatOrNull()?.coerceIn(1f, 15f) ?: 4.5f,
            bitPerfectUsbDacEnabled = prefs[AppSettingsKeys.keyBitPerfectUsbDac] ?: false,
            musicCrossfadeSeconds = (prefs[AppSettingsKeys.keyMusicCrossfadeSeconds] ?: 0).coerceIn(0, 12),
            musicSmoothPauseResumeFade = prefs[AppSettingsKeys.keyMusicSmoothFade] ?: false,
            musicPlayerSkin = prefs[AppSettingsKeys.keyMusicPlayerSkin]?.takeIf { it.isNotBlank() } ?: "DYNAMIC_COVER_MATERIAL_YOU",
            musicVisualizerStyle = prefs[AppSettingsKeys.keyMusicVisualizerStyle]?.takeIf { it.isNotBlank() } ?: "ALBUM_ART",
            audiobookSmartRewindMode = AudiobookSmartRewindMode.fromStored(
                prefs[AppSettingsKeys.keyAudiobookSmartRewindMode]
            ),
            audiobookSleepTimerDefaultPreset = prefs[AppSettingsKeys.keyAudiobookSleepTimerDefaultPreset]
                ?.takeIf { it.isNotBlank() } ?: "MIN_30",
            audiobookSleepFadeOutEnabled = prefs[AppSettingsKeys.keyAudiobookSleepFadeOutEnabled] ?: true,
            audiobookSleepChimeEnabled = prefs[AppSettingsKeys.keyAudiobookSleepChimeEnabled] ?: true,
            audiobookShakeToExtendEnabled = prefs[AppSettingsKeys.keyAudiobookShakeToExtendEnabled] ?: false,
            audiobookShakeSensitivity = prefs[AppSettingsKeys.keyAudiobookShakeSensitivity]
                ?.takeIf { it.isNotBlank() } ?: "MEDIUM",
            audiobookFaceDownPauseEnabled = prefs[AppSettingsKeys.keyAudiobookFaceDownPauseEnabled] ?: false,
            audiobookFaceDownAutoResumeEnabled = prefs[AppSettingsKeys.keyAudiobookFaceDownAutoResumeEnabled] ?: true,
            skipSilenceThresholdMode = SkipSilenceThresholdMode.fromStored(
                prefs[AppSettingsKeys.keySkipSilenceThresholdMode]
            ),
            defaultSyncConflictPolicy = prefs[AppSettingsKeys.keyDefaultSyncConflictPolicy]
                ?.takeIf { it.isNotBlank() } ?: "KEEP_BOTH",
            transferHistoryRetentionDays = (prefs[AppSettingsKeys.keyTransferHistoryRetentionDays]
                ?: AppSettings.DEFAULT_TRANSFER_HISTORY_RETENTION_DAYS).coerceIn(0, 365),
            saveTransferConversionHistory = prefs[AppSettingsKeys.keySaveTransferConversionHistory] ?: true,
            excludePrivateHiddenFromHistory = prefs[AppSettingsKeys.keyExcludePrivateHiddenFromHistory] ?: true,
            remoteAiReadTimeoutSec = (prefs[AppSettingsKeys.keyRemoteAiReadTimeoutSec]
                ?: AppSettings.DEFAULT_REMOTE_AI_READ_TIMEOUT_SEC).coerceIn(0, 3600),
            remoteAiTierPreference = RemoteAiTierPreference.fromStored(
                prefs[AppSettingsKeys.keyRemoteAiTierPreference]
            ),
            musicHeadsetDoubleAction = prefs[AppSettingsKeys.keyMusicHeadsetDouble]?.takeIf { it.isNotBlank() } ?: "NEXT_TRACK",
            musicHeadsetTripleAction = prefs[AppSettingsKeys.keyMusicHeadsetTriple]?.takeIf { it.isNotBlank() } ?: "PREVIOUS_TRACK",
            musicHeadsetLongAction = prefs[AppSettingsKeys.keyMusicHeadsetLong]?.takeIf { it.isNotBlank() } ?: "TOGGLE_FAVORITE",
            pdfColorTheme = prefs[AppSettingsKeys.keyPdfColorTheme]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_PDF_COLOR_THEME,
            comicReadingMode = prefs[AppSettingsKeys.keyComicReadingMode]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_COMIC_READING_MODE,
            comicTrimWhitespace = prefs[AppSettingsKeys.keyComicTrimWhitespace] ?: false,
            epubTheme = prefs[AppSettingsKeys.keyEpubTheme]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_EPUB_THEME,
            epubFontFamily = prefs[AppSettingsKeys.keyEpubFontFamily]?.takeIf { it.isNotBlank() } ?: AppSettings.DEFAULT_EPUB_FONT_FAMILY,
            epubFontSizeSp = (prefs[AppSettingsKeys.keyEpubFontSizeSp] ?: AppSettings.DEFAULT_EPUB_FONT_SIZE_SP).coerceIn(12, 32),
            epubLineHeightMultiplier = ((prefs[AppSettingsKeys.keyEpubLineHeightPct]
                ?: (AppSettings.DEFAULT_EPUB_LINE_HEIGHT_MULT * 100f).toInt()).coerceIn(115, 220)) / 100f,
            epubMarginDp = (prefs[AppSettingsKeys.keyEpubMarginDp] ?: AppSettings.DEFAULT_EPUB_MARGIN_DP).coerceIn(8, 48),
            eligibleFoldersOnlyScopes = prefs[AppSettingsKeys.keyEligibleFoldersOnlyScopes]
                ?.mapNotNull { FolderVisibilityScope.fromStored(it) }
                ?.toSet()
                .orEmpty(),
            proCameraPresetsJson = prefs[AppSettingsKeys.keyProCameraPresetsJson]?.takeIf { it.isNotBlank() } ?: "{}",
            photoScanStickyDateIso = prefs[AppSettingsKeys.keyPhotoScanStickyDateIso].orEmpty().trim(),
            unattendedPqPublicKeyBase64 = prefs[AppSettingsKeys.keyUnattendedPqPubKeyBase64].orEmpty(),
            unattendedPqKeyIdHex = prefs[AppSettingsKeys.keyUnattendedPqKeyIdHex].orEmpty(),
            unattendedPqKeyCreatedAtMs = prefs[AppSettingsKeys.keyUnattendedPqKeyCreatedAtMs] ?: 0L,
            unattendedAutoBackupIntervalHours = (prefs[AppSettingsKeys.keyUnattendedAutoBackupIntervalHours] ?: 0).coerceAtLeast(0),
            unattendedAutoBackupTreeUri = prefs[AppSettingsKeys.keyUnattendedAutoBackupTreeUri].orEmpty(),
            unattendedAutoBackupFolderLabel = prefs[AppSettingsKeys.keyUnattendedAutoBackupFolderLabel].orEmpty(),
            unattendedAutoBackupIncludeCredentials = prefs[AppSettingsKeys.keyUnattendedAutoBackupIncludeCreds] ?: false,
            unattendedAutoBackupLastRunAtMs = prefs[AppSettingsKeys.keyUnattendedAutoBackupLastRunAtMs] ?: 0L
        ).let { AppSettingsAppBackupCodec.applyFromPrefs(prefs, it) }
            .let { AppSettingsSecurityCodec.applyFromPrefs(prefs, it) }
            .let { AppSettingsNotepadCodec.applyFromPrefs(prefs, it) }
    
    }
}
