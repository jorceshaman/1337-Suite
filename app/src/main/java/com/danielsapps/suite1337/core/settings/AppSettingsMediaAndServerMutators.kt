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

    // ---- Editing & Smart Share Defaults ----
internal suspend fun AppSettingsPreferences.setDefaultVideoCodecImpl(codec: VideoCodecOption) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultVideoCodec] = codec.name }
    }

internal suspend fun AppSettingsPreferences.setDefaultAudioCodecImpl(codec: AudioCodecOption) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultAudioCodec] = codec.name }
    }

internal suspend fun AppSettingsPreferences.setDefaultImageFormatImpl(format: ImageOutputFormat) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultImageFormat] = format.name }
    }

internal suspend fun AppSettingsPreferences.setStrictSizeCapDefaultImpl(strict: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyStrictSizeCapDefault] = strict }
    }

internal suspend fun AppSettingsPreferences.setSaveSmartShareToGalleryDefaultImpl(save: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keySaveSmartShareToGallery] = save }
    }

internal suspend fun AppSettingsPreferences.setEnableCustomFfmpegConsoleImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyEnableCustomFfmpegConsole] = enabled }
    }

    // ---- Playback & Scanner Defaults ----
internal suspend fun AppSettingsPreferences.setDefaultPlayerEngineImpl(pref: PlayerEnginePreference) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultPlayerEngine] = pref.name }
    }

internal suspend fun AppSettingsPreferences.setAutoPipEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutoPipEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setBackgroundAudioEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyBackgroundAudioEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setShowVideosInAndroidAutoImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyShowVideosInAndroidAuto] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAutoVoiceFocusInCarImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutoVoiceFocusInCar] = enabled }
    }

internal suspend fun AppSettingsPreferences.setIncludeUnlockedHiddenInAndroidAutoImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyIncludeUnlockedHiddenInAndroidAuto] = enabled }
    }

internal suspend fun AppSettingsPreferences.setMidiSoundFontImpl(localPath: String, displayName: String) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyMidiSoundFontPath] = localPath
            prefs[AppSettingsKeys.keyMidiSoundFontDisplayName] = displayName
        }
    }

internal suspend fun AppSettingsPreferences.clearMidiSoundFontImpl() {
        val oldPath = settingsState.value.midiSoundFontPath
        context.appSettingsDataStore.edit { prefs ->
            prefs.remove(AppSettingsKeys.keyMidiSoundFontPath)
            prefs.remove(AppSettingsKeys.keyMidiSoundFontDisplayName)
        }
        if (!oldPath.isNullOrBlank()) {
            runCatching {
                val f = File(oldPath)
                if (f.exists() && f.canonicalFile.toPath().startsWith(context.filesDir.canonicalFile.toPath())) {
                    f.delete()
                }
            }
        }
    }

internal suspend fun AppSettingsPreferences.importMidiSoundFontFromUriImpl(uri: Uri, displayName: String?): Result<String> {
        return withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.filesDir, "soundfonts").apply { mkdirs() }
                // Clean up prior imported soundfonts so internal storage doesn't bloat
                dir.listFiles()?.forEach { runCatching { it.delete() } }
                val safeName = (displayName ?: uri.lastPathSegment ?: "custom.sf2")
                    .substringAfterLast('/')
                    .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    .let {
                        val lower = it.lowercase(Locale.US)
                        if (lower.endsWith(".sf2") || lower.endsWith(".sf3")) it else "$it.sf2"
                    }
                val dest = File(dir, safeName)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Unable to open selected .sf2/.sf3 SoundFont file.")
                require(dest.length() > 64L) { "Selected SoundFont file appears empty or unreadable." }
                setMidiSoundFont(dest.absolutePath, safeName)
                safeName
            }
        }
    }

internal suspend fun AppSettingsPreferences.setScanExactDuplicatesDefaultImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyScanExactDuplicates] = enabled }
    }

internal suspend fun AppSettingsPreferences.setScanSimilarPhotosDefaultImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyScanSimilarPhotos] = enabled }
    }

internal suspend fun AppSettingsPreferences.setScanCorruptFilesDefaultImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyScanCorruptFiles] = enabled }
    }

internal suspend fun AppSettingsPreferences.setDeepCorruptDecodeDefaultImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDeepCorruptDecode] = enabled }
    }

internal suspend fun AppSettingsPreferences.setDefaultDuplicateStrategyImpl(strategy: DuplicateSelectionStrategy) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultDuplicateStrategy] = strategy.name }
    }

    // ---- File Explorer Workspace ----
internal suspend fun AppSettingsPreferences.setExplorerOpenTabsImpl(raw: String, activeIndex: Int) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyExplorerOpenTabsRaw] = raw
            prefs[AppSettingsKeys.keyExplorerActiveTabIndex] = activeIndex.coerceAtLeast(0)
        }
    }

internal suspend fun AppSettingsPreferences.setExplorerHomeTabsImpl(raw: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerHomeTabsRaw] = raw }
    }

internal suspend fun AppSettingsPreferences.setExplorerBookmarksImpl(raw: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerBookmarksRaw] = raw }
    }

internal suspend fun AppSettingsPreferences.setExplorerSafMountsImpl(raw: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerSafMountsRaw] = raw }
    }

internal suspend fun AppSettingsPreferences.setExplorerViewModeImpl(mode: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerViewMode] = mode }
    }

internal suspend fun AppSettingsPreferences.setExplorerSortImpl(field: String, ascending: Boolean, foldersFirst: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyExplorerSortField] = field
            prefs[AppSettingsKeys.keyExplorerSortAscending] = ascending
            prefs[AppSettingsKeys.keyExplorerFoldersFirst] = foldersFirst
        }
    }

internal suspend fun AppSettingsPreferences.setExplorerShowHiddenFilesImpl(show: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerShowHiddenFiles] = show }
    }

internal suspend fun AppSettingsPreferences.setExplorerRemoteThumbModeImpl(mode: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerRemoteThumbMode] = mode }
    }

internal suspend fun AppSettingsPreferences.setThumbnailsRootFolderPathImpl(path: String) {
        val clean = path.trim().ifBlank { AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyThumbnailsRootFolderPath] = clean }
    }

internal suspend fun AppSettingsPreferences.setExplorerShowThumbnailsImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyExplorerShowThumbnails] = enabled
            prefs[AppSettingsKeys.keyHasMigratedMirroredThumbDbV1] = true
        }
    }

internal suspend fun AppSettingsPreferences.setGenerateHashesWithThumbnailsImpl(enabled: Boolean) {
    context.appSettingsDataStore.edit { it[AppSettingsKeys.keyGenerateHashesWithThumbnails] = enabled }
}

internal suspend fun AppSettingsPreferences.setThumbHashScopeModeImpl(
    mode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode,
) {
    context.appSettingsDataStore.edit { it[AppSettingsKeys.keyThumbHashScopeMode] = mode.name }
}

internal suspend fun AppSettingsPreferences.setThumbHashFullReadThresholdImpl(
    threshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold,
) {
    context.appSettingsDataStore.edit { it[AppSettingsKeys.keyThumbHashFullReadThreshold] = threshold.name }
}

internal suspend fun AppSettingsPreferences.setDefaultSyncUseHashVerificationImpl(enabled: Boolean) {
    context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultSyncUseHashVerification] = enabled }
}

internal suspend fun AppSettingsPreferences.setDefaultSyncIgnoreDuplicateHashFilesImpl(enabled: Boolean) {
    context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultSyncIgnoreDuplicateHashFiles] = enabled }
}

internal suspend fun AppSettingsPreferences.setDefaultSameNameDifferentHashPolicyImpl(policyName: String) {
    val clean = policyName.trim().ifBlank { "ASK_ON_MANUAL_RENAME_BACKGROUND" }
    context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultSameNameDifferentHashPolicy] = clean }
}

/**
 * First-upgrade migration: ensures stale `LOCAL_CACHE` / `OFF` remote thumbnail modes or legacy
 * `smbThumbPackEnabled = false` flags are migrated once to the mirrored local `thumbs.1337db`
 * store with thumbnails enabled. Subsequent user toggles are respected.
 */
internal suspend fun AppSettingsPreferences.migrateExplorerRemoteThumbModeToInFolderPackImpl() {
    context.appSettingsDataStore.edit { prefs ->
        if (prefs[AppSettingsKeys.keyHasMigratedMirroredThumbDbV1] != true) {
            prefs[AppSettingsKeys.keyExplorerRemoteThumbMode] = "SHARED_PACK"
            prefs[AppSettingsKeys.keyExplorerShowThumbnails] = true
            prefs[AppSettingsKeys.keyExplorerRemoteThumbModeInFolderMigrated] = true
            prefs[AppSettingsKeys.keyHasMigratedMirroredThumbDbV1] = true
            return@edit
        }
        if (prefs[AppSettingsKeys.keyExplorerRemoteThumbModeInFolderMigrated] != true) {
            if (prefs[AppSettingsKeys.keyExplorerRemoteThumbMode]?.trim()?.uppercase() == "LOCAL_CACHE") {
                prefs[AppSettingsKeys.keyExplorerRemoteThumbMode] = "SHARED_PACK"
            }
            prefs[AppSettingsKeys.keyExplorerRemoteThumbModeInFolderMigrated] = true
        }
    }
}

    // ---- Opt-In Privileged Explorer Backends ----
internal suspend fun AppSettingsPreferences.setExplorerEnableShizukuImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerEnableShizuku] = enabled }
    }

internal suspend fun AppSettingsPreferences.setExplorerEnableRootImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyExplorerEnableRoot] = enabled
            if (!enabled) {
                prefs[AppSettingsKeys.keyLanServerRootPortForwarding] = false
            }
        }
    }

    // ---- Cryptomator Vault Bookmarks & Rename Presets ----
internal suspend fun AppSettingsPreferences.setCryptomatorBookmarksRawImpl(raw: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyCryptomatorBookmarksRaw] = raw }
    }

internal suspend fun AppSettingsPreferences.setRenamePresetsRawImpl(raw: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRenamePresetsRaw] = raw }
    }

    // ---- External Automation (Tasker / MacroDroid) ----
internal suspend fun AppSettingsPreferences.setExternalAutomationEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExternalAutomationEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAutomationAllowSyncPairImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutomationAllowSyncPair] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAutomationAllowAiWorkflowImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutomationAllowAiWorkflow] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAutomationAllowLocalServerImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutomationAllowLocalServer] = enabled }
    }

    // ---- On-Device LAN File Server Host ----
internal suspend fun AppSettingsPreferences.setLanServerScopedRootPathImpl(path: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerScopedRootPath] = path.trim() }
    }

internal suspend fun AppSettingsPreferences.setLanServerEnableFtpImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerEnableFtp] = enabled }
    }

internal suspend fun AppSettingsPreferences.setLanServerFtpPortImpl(port: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerFtpPort] = port.coerceIn(1024, 65535) }
    }

internal suspend fun AppSettingsPreferences.setLanServerRequireFtpsTlsImpl(requireTls: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerRequireFtpsTls] = requireTls }
    }

internal suspend fun AppSettingsPreferences.setLanServerEnableWebDavImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerEnableWebDav] = enabled }
    }

internal suspend fun AppSettingsPreferences.setLanServerWebDavPortImpl(port: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerWebDavPort] = port.coerceIn(1024, 65535) }
    }

internal suspend fun AppSettingsPreferences.setLanServerEnableSmbImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerEnableSmb] = enabled }
    }

internal suspend fun AppSettingsPreferences.setLanServerSmbPortImpl(port: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerSmbPort] = port.coerceIn(1024, 65535) }
    }

internal suspend fun AppSettingsPreferences.setLanServerSmbShareNameImpl(name: String) {
        val clean = name.trim().replace(Regex("[^A-Za-z0-9_-]"), "").ifBlank { "Suite1337" }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerSmbShareName] = clean }
    }

internal suspend fun AppSettingsPreferences.setLanServerReadOnlyImpl(readOnly: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerReadOnly] = readOnly }
    }

internal suspend fun AppSettingsPreferences.setLanServerRequireAuthImpl(requireAuth: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyLanServerRequireAuth] = requireAuth
            if (requireAuth) {
                prefs[AppSettingsKeys.keyLanServerAllowAnonymousRead] = false
            }
        }
    }

internal suspend fun AppSettingsPreferences.setLanServerAllowAnonymousReadImpl(allowAnonymous: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyLanServerAllowAnonymousRead] = allowAnonymous
            prefs[AppSettingsKeys.keyLanServerRequireAuth] = !allowAnonymous
        }
    }

internal suspend fun AppSettingsPreferences.setLanServerIdleTimeoutMinutesImpl(minutes: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerIdleTimeoutMinutes] = minutes.coerceIn(0, 240) }
    }

internal suspend fun AppSettingsPreferences.setLanServerRootPortForwardingImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyLanServerRootPortForwarding] = enabled }
    }

    // ---- Music Surface & Non-Destructive Visibility Scope ----
internal suspend fun AppSettingsPreferences.setMusicAllowedFolderBucketsImpl(buckets: Set<String>) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicAllowedFolderBuckets] = buckets }
    }

internal suspend fun AppSettingsPreferences.toggleMusicAllowedFolderBucketImpl(bucketId: String) {
        val clean = bucketId.trim()
        if (clean.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyMusicAllowedFolderBuckets].orEmpty().toMutableSet()
            if (!current.add(clean)) {
                current.remove(clean)
            }
            prefs[AppSettingsKeys.keyMusicAllowedFolderBuckets] = current
        }
    }

internal suspend fun AppSettingsPreferences.setMusicArtistHiddenImpl(artist: String, hidden: Boolean) {
        val clean = artist.trim()
        if (clean.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyMusicHiddenArtists].orEmpty().toMutableSet()
            if (hidden) current.add(clean) else current.remove(clean)
            prefs[AppSettingsKeys.keyMusicHiddenArtists] = current
        }
    }

internal suspend fun AppSettingsPreferences.setMusicAlbumHiddenImpl(albumKey: String, hidden: Boolean) {
        val clean = albumKey.trim()
        if (clean.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyMusicHiddenAlbums].orEmpty().toMutableSet()
            if (hidden) current.add(clean) else current.remove(clean)
            prefs[AppSettingsKeys.keyMusicHiddenAlbums] = current
        }
    }

internal suspend fun AppSettingsPreferences.setMusicSourceFilterImpl(sourceFilter: String) {
        val clean = sourceFilter.trim().ifBlank { AppSettings.DEFAULT_MUSIC_SOURCE_FILTER }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicSourceFilter] = clean }
    }

internal suspend fun AppSettingsPreferences.setMusicSurfaceGroupByGenreImpl(groupByGenre: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicSurfaceGroupByGenre] = groupByGenre }
    }

internal suspend fun AppSettingsPreferences.setNavidromeWifiStreamQualityImpl(qualityKey: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyNavidromeWifiStreamQuality] = qualityKey.trim().ifBlank { AppSettings.DEFAULT_NAVIDROME_WIFI_QUALITY }
        }
    }

internal suspend fun AppSettingsPreferences.setNavidromeRemoteStreamQualityImpl(qualityKey: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyNavidromeRemoteStreamQuality] = qualityKey.trim().ifBlank { AppSettings.DEFAULT_NAVIDROME_REMOTE_QUALITY }
        }
    }

internal suspend fun AppSettingsPreferences.setStreamReadAheadBufferSecImpl(seconds: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyStreamReadAheadBufferSec] = seconds.coerceIn(5, 180)
        }
    }

internal suspend fun AppSettingsPreferences.setNavidromeOfflineCacheCapGbImpl(capGb: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyNavidromeOfflineCacheCapGb] = capGb.coerceIn(1, 100)
        }
    }

internal suspend fun AppSettingsPreferences.setJellyfinRemoteMaxBitrateMbpsImpl(mbps: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyJellyfinRemoteMaxBitrateMbps] = mbps.coerceIn(1, 120)
        }
    }

internal suspend fun AppSettingsPreferences.setJellyfinRemoteMaxResolutionHeightImpl(height: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyJellyfinRemoteMaxResHeight] = height.coerceIn(360, 2160)
        }
    }

internal suspend fun AppSettingsPreferences.setJellyfinOfflineCacheCapGbImpl(capGb: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyJellyfinOfflineCacheCapGb] = capGb.coerceIn(1, 200)
        }
    }

internal suspend fun AppSettingsPreferences.setAudiobookshelfOfflineCacheCapGbImpl(capGb: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyAudiobookshelfOfflineCacheCapGb] = capGb.coerceIn(1, 200)
        }
    }

internal suspend fun AppSettingsPreferences.setPodcastAutoDownloadOnWifiImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyPodcastAutoDownloadOnWifi] = enabled }
    }

internal suspend fun AppSettingsPreferences.setPodcastAutoDownloadRequiresChargingImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyPodcastAutoDownloadRequiresCharging] = enabled }
    }

internal suspend fun AppSettingsPreferences.setPodcastPrunePlayedAfterHoursImpl(hours: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyPodcastPrunePlayedAfterHours] = hours }
    }

internal suspend fun AppSettingsPreferences.setPodcastRefreshIntervalHoursImpl(hours: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyPodcastRefreshIntervalHours] = hours.coerceIn(0, 24) }
    }

internal suspend fun AppSettingsPreferences.resetMusicCatalogScopeImpl() {
        context.appSettingsDataStore.edit { prefs ->
            prefs.remove(AppSettingsKeys.keyMusicAllowedFolderBuckets)
            prefs.remove(AppSettingsKeys.keyMusicHiddenArtists)
            prefs.remove(AppSettingsKeys.keyMusicHiddenAlbums)
            prefs[AppSettingsKeys.keyMusicSourceFilter] = AppSettings.DEFAULT_MUSIC_SOURCE_FILTER
        }
    }

internal suspend fun AppSettingsPreferences.saveMusicDspStateImpl(userPresetsJson: String, outputProfilesJson: String, autoOutputProfilesEnabled: Boolean, perBtDeviceProfiles: Boolean, replayGainMode: String, replayGainPreventClipping: Boolean, softLimiterEnabled: Boolean, crossfadeSeconds: Int, smoothPauseResumeFade: Boolean, peqEnabled: Boolean, peqBandsJson: String, peqPreampDb: Float, bs2bPreset: String, bs2bCutoffHz: Int, bs2bFeedDb: Float, bitPerfectUsbDacEnabled: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyMusicEqUserPresetsJson] = userPresetsJson
            prefs[AppSettingsKeys.keyMusicDspOutputProfilesJson] = outputProfilesJson
            prefs[AppSettingsKeys.keyMusicAutoOutputProfiles] = autoOutputProfilesEnabled
            prefs[AppSettingsKeys.keyMusicPerBtDeviceProfiles] = perBtDeviceProfiles
            prefs[AppSettingsKeys.keyMusicReplayGainMode] = replayGainMode
            prefs[AppSettingsKeys.keyMusicReplayGainPreventClip] = replayGainPreventClipping
            prefs[AppSettingsKeys.keyMusicSoftLimiter] = softLimiterEnabled
            prefs[AppSettingsKeys.keyMusicPeqEnabled] = peqEnabled
            prefs[AppSettingsKeys.keyMusicPeqBandsJson] = peqBandsJson
            prefs[AppSettingsKeys.keyMusicPeqPreampDb] = peqPreampDb.coerceIn(-24f, 24f).toString()
            prefs[AppSettingsKeys.keyMusicBs2bPreset] = bs2bPreset
            prefs[AppSettingsKeys.keyMusicBs2bCutoffHz] = bs2bCutoffHz.coerceIn(300, 2000)
            prefs[AppSettingsKeys.keyMusicBs2bFeedDb] = bs2bFeedDb.coerceIn(1f, 15f).toString()
            prefs[AppSettingsKeys.keyBitPerfectUsbDac] = bitPerfectUsbDacEnabled
            prefs[AppSettingsKeys.keyMusicCrossfadeSeconds] = crossfadeSeconds.coerceIn(0, 12)
            prefs[AppSettingsKeys.keyMusicSmoothFade] = smoothPauseResumeFade
        }
    }

internal suspend fun AppSettingsPreferences.setMusicPlayerSkinImpl(skinName: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicPlayerSkin] = skinName }
    }

internal suspend fun AppSettingsPreferences.setMusicHeadsetButtonActionsImpl(doublePress: String, triplePress: String, longPress: String) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyMusicHeadsetDouble] = doublePress
            prefs[AppSettingsKeys.keyMusicHeadsetTriple] = triplePress
            prefs[AppSettingsKeys.keyMusicHeadsetLong] = longPress
        }
    }

internal suspend fun AppSettingsPreferences.setPdfColorThemeImpl(theme: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyPdfColorTheme] = theme.trim().ifBlank { AppSettings.DEFAULT_PDF_COLOR_THEME }
        }
    }

internal suspend fun AppSettingsPreferences.setComicReadingModeImpl(mode: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyComicReadingMode] = mode.trim().ifBlank { AppSettings.DEFAULT_COMIC_READING_MODE }
        }
    }

internal suspend fun AppSettingsPreferences.setComicTrimWhitespaceImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyComicTrimWhitespace] = enabled }
    }

internal suspend fun AppSettingsPreferences.setEpubThemeImpl(theme: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyEpubTheme] = theme.trim().ifBlank { AppSettings.DEFAULT_EPUB_THEME }
        }
    }

internal suspend fun AppSettingsPreferences.setEpubFontFamilyImpl(family: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyEpubFontFamily] = family.trim().ifBlank { AppSettings.DEFAULT_EPUB_FONT_FAMILY }
        }
    }

internal suspend fun AppSettingsPreferences.setEpubFontSizeSpImpl(sizeSp: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyEpubFontSizeSp] = sizeSp.coerceIn(12, 32) }
    }

internal suspend fun AppSettingsPreferences.setEpubLineHeightMultiplierImpl(multiplier: Float) {
        val pct = (multiplier * 100f).toInt().coerceIn(115, 220)
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyEpubLineHeightPct] = pct }
    }

internal suspend fun AppSettingsPreferences.setEpubMarginDpImpl(marginDp: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyEpubMarginDp] = marginDp.coerceIn(8, 48) }
    }

internal suspend fun AppSettingsPreferences.setScopeEligibleFoldersOnlyImpl(scope: FolderVisibilityScope, enabled: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            val updated = LinkedHashSet(prefs[AppSettingsKeys.keyEligibleFoldersOnlyScopes].orEmpty())
            if (enabled) updated.add(scope.name) else updated.remove(scope.name)
            prefs[AppSettingsKeys.keyEligibleFoldersOnlyScopes] = updated
        }
    }

internal suspend fun AppSettingsPreferences.setUnattendedPqPublicKeyImpl(publicKeyBase64: String, keyIdHex: String, createdAtMs: Long) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyUnattendedPqPubKeyBase64] = publicKeyBase64
            prefs[AppSettingsKeys.keyUnattendedPqKeyIdHex] = keyIdHex
            prefs[AppSettingsKeys.keyUnattendedPqKeyCreatedAtMs] = createdAtMs
        }
    }

internal suspend fun AppSettingsPreferences.clearUnattendedPqPublicKeyImpl() {
        context.appSettingsDataStore.edit { prefs ->
            prefs.remove(AppSettingsKeys.keyUnattendedPqPubKeyBase64)
            prefs.remove(AppSettingsKeys.keyUnattendedPqKeyIdHex)
            prefs.remove(AppSettingsKeys.keyUnattendedPqKeyCreatedAtMs)
            prefs[AppSettingsKeys.keyUnattendedAutoBackupIntervalHours] = 0
        }
    }

internal suspend fun AppSettingsPreferences.setUnattendedAutoBackupIntervalHoursImpl(hours: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyUnattendedAutoBackupIntervalHours] = hours.coerceAtLeast(0) }
    }

internal suspend fun AppSettingsPreferences.setUnattendedAutoBackupTreeImpl(treeUri: String, label: String) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyUnattendedAutoBackupTreeUri] = treeUri
            prefs[AppSettingsKeys.keyUnattendedAutoBackupFolderLabel] = label
        }
    }

internal suspend fun AppSettingsPreferences.setUnattendedAutoBackupIncludeCredentialsImpl(include: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyUnattendedAutoBackupIncludeCreds] = include }
    }

internal suspend fun AppSettingsPreferences.setUnattendedAutoBackupLastRunAtMsImpl(timestampMs: Long) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyUnattendedAutoBackupLastRunAtMs] = timestampMs }
    }

internal suspend fun AppSettingsPreferences.setAppThemeModeImpl(mode: AppThemeMode) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAppThemeMode] = mode.name }
    }

internal suspend fun AppSettingsPreferences.setExplorerBackScrollBehaviorImpl(behavior: ExplorerBackScrollBehavior) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExplorerBackScrollBehavior] = behavior.name }
    }

internal suspend fun AppSettingsPreferences.setMusicVisualizerStyleImpl(styleName: String) {
        val clean = styleName.trim().ifBlank { "ALBUM_ART" }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicVisualizerStyle] = clean }
    }

internal suspend fun AppSettingsPreferences.setMusicReplayGainModeOnlyImpl(modeName: String) {
        val clean = modeName.trim().ifBlank { "OFF" }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicReplayGainMode] = clean }
    }

internal suspend fun AppSettingsPreferences.setMusicCrossfadeSecondsOnlyImpl(seconds: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyMusicCrossfadeSeconds] = seconds.coerceIn(0, 12) }
    }

internal suspend fun AppSettingsPreferences.setAudiobookSmartRewindModeImpl(mode: AudiobookSmartRewindMode) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookSmartRewindMode] = mode.name }
    }

internal suspend fun AppSettingsPreferences.setSkipSilenceThresholdModeImpl(mode: SkipSilenceThresholdMode) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keySkipSilenceThresholdMode] = mode.name }
    }

internal suspend fun AppSettingsPreferences.setDefaultSyncConflictPolicyImpl(policyName: String) {
        val clean = policyName.trim().ifBlank { "KEEP_BOTH" }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultSyncConflictPolicy] = clean }
    }

internal suspend fun AppSettingsPreferences.setTransferHistoryRetentionDaysImpl(days: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyTransferHistoryRetentionDays] = days.coerceIn(0, 365) }
    }

internal suspend fun AppSettingsPreferences.setRemoteAiReadTimeoutSecImpl(seconds: Int) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRemoteAiReadTimeoutSec] = seconds.coerceIn(0, 3600) }
    }

internal suspend fun AppSettingsPreferences.setRemoteAiTierPreferenceImpl(pref: RemoteAiTierPreference) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRemoteAiTierPreference] = pref.name }
    }

internal suspend fun AppSettingsPreferences.saveVolumeBoosterConfigImpl(
    boostPercent: Int,
    maxCapPercent: Int,
    curveName: String,
    boostExternalApps: Boolean,
    antiClipLimiterEnabled: Boolean,
    autoResetOnHeadsetConnect: Boolean,
    perOutputBoostMemoryEnabled: Boolean,
    savedPerOutputJson: String,
    safetyWarningAccepted: Boolean,
    highCapWarningAccepted: Boolean,
    lastNonZeroBoostPercent: Int,
    levelerMode: String = "OFF",
    lastActiveLevelerMode: String = "MOVIE_NIGHT",
    levelerStrengthPercent: Int = 70,
    voiceClarityLift: Boolean = true,
    autoEnableLevelerForInAppVideos: Boolean = false,
    levelerExcludedPackages: Set<String> = emptySet()
) {
    val safeCap = maxCapPercent.coerceIn(10, 100)
    val normalizedExcluded = levelerExcludedPackages
        .mapNotNull { it.trim().lowercase(java.util.Locale.US).takeIf { p -> p.isNotEmpty() } }
        .toSet()
    context.appSettingsDataStore.edit { prefs ->
        prefs[AppSettingsKeys.keyVolumeBoosterMaxCapPercent] = safeCap
        prefs[AppSettingsKeys.keyVolumeBoosterBoostPercent] = boostPercent.coerceIn(0, safeCap)
        prefs[AppSettingsKeys.keyVolumeBoosterCurve] = curveName.trim().ifBlank { "LINEAR_DB" }
        prefs[AppSettingsKeys.keyVolumeBoosterExternalApps] = boostExternalApps
        prefs[AppSettingsKeys.keyVolumeBoosterAntiClipEnabled] = antiClipLimiterEnabled
        prefs[AppSettingsKeys.keyVolumeBoosterAutoResetHeadset] = autoResetOnHeadsetConnect
        prefs[AppSettingsKeys.keyVolumeBoosterPerOutputMemory] = perOutputBoostMemoryEnabled
        prefs[AppSettingsKeys.keyVolumeBoosterSavedPerOutputJson] = savedPerOutputJson.ifBlank { "{}" }
        prefs[AppSettingsKeys.keyVolumeBoosterSafetyAccepted] = safetyWarningAccepted
        prefs[AppSettingsKeys.keyVolumeBoosterHighCapAccepted] = highCapWarningAccepted
        prefs[AppSettingsKeys.keyVolumeBoosterLastNonZeroPercent] = lastNonZeroBoostPercent.coerceIn(1, safeCap)
        prefs[AppSettingsKeys.keyVolumeBoosterLevelerMode] = levelerMode.trim().ifBlank { "OFF" }
        prefs[AppSettingsKeys.keyVolumeBoosterLastActiveLevelerMode] = lastActiveLevelerMode.trim().ifBlank { "MOVIE_NIGHT" }
        prefs[AppSettingsKeys.keyVolumeBoosterLevelerStrengthPercent] = levelerStrengthPercent.coerceIn(25, 100)
        prefs[AppSettingsKeys.keyVolumeBoosterVoiceClarityLift] = voiceClarityLift
        prefs[AppSettingsKeys.keyVolumeBoosterAutoVideoLeveler] = autoEnableLevelerForInAppVideos
        prefs[AppSettingsKeys.keyVolumeBoosterExcludedPackages] = normalizedExcluded
    }
}

