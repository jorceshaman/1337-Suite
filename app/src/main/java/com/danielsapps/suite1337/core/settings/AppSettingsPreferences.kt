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

private val Context.defaultAppSettingsDataStore by preferencesDataStore(
    name = "gallery_filter_preferences",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

private val testDataStoresByContext = java.util.WeakHashMap<Context, androidx.datastore.core.DataStore<Preferences>>()

internal val Context.appSettingsDataStore: androidx.datastore.core.DataStore<Preferences>
    get() = synchronized(testDataStoresByContext) { testDataStoresByContext[this] } ?: this.defaultAppSettingsDataStore

internal fun registerAppSettingsDataStoreForTest(
    context: Context,
    dataStore: androidx.datastore.core.DataStore<Preferences>
) {
    synchronized(testDataStoresByContext) {
        testDataStoresByContext[context] = dataStore
    }
}


/**
 * Single source of truth for all user preferences across Gallery, Storage & Export,
 * Setup Wizard, Biometric Privacy Lock, Folder Tags (mirrored to Room [FolderTagDao]),
 * Pins, Favorites, Custom Covers, Editors, Smart Share, Playback, Recycle Bin,
 * Duplicate/Corrupt Scanner, and Global Feature Hiding.
 */
class AppSettingsPreferences(
    internal val context: Context,
    private val folderTagDao: FolderTagDao? = null,
    private val folderTagDaoProvider: (() -> FolderTagDao)? = null,
    private val favoriteMediaDaoProvider: (() -> FavoriteMediaDao)? = null,
    internal val isPrivacyUnlockedFlow: Flow<Boolean> = flowOf(true)
) : FolderTagOverrideStore {

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch(Dispatchers.IO) {
            try {
                migrateExplorerRemoteThumbModeToInFolderPackImpl()
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort one-time migration; the default already resolves to SHARED_PACK.
            }
        }
    }

    internal fun resolveFolderTagDao(): FolderTagDao? = folderTagDao ?: folderTagDaoProvider?.invoke()
    internal fun resolveFavoriteMediaDao(): FavoriteMediaDao? = favoriteMediaDaoProvider?.invoke()


    internal val _sessionShowHiddenFolders = MutableStateFlow(false)
    val sessionShowHiddenFolders: StateFlow<Boolean> = _sessionShowHiddenFolders.asStateFlow()

    internal val safeDataFlow: Flow<Preferences> = context.appSettingsDataStore.data.catch { err ->
        if (err is IOException) emit(emptyPreferences()) else throw err
    }

    val settingsFlow: Flow<AppSettings> = run {
        val baseFlow = safeDataFlow.map(AppSettingsPrefsCodec::mapPreferences)
        val withFavorites = if (favoriteMediaDaoProvider == null) {
            baseFlow
        } else {
            val roomFavoritesFlow = flow {
                val dao = favoriteMediaDaoProvider.invoke()
                val legacyFavs = safeDataFlow.first()[AppSettingsKeys.keyFavoriteUris].orEmpty()
                if (legacyFavs.isNotEmpty()) {
                    runCatching {
                        dao.insertAllChunked(legacyFavs.map { FavoriteMediaEntity(uri = it) })
                        context.appSettingsDataStore.edit { prefs -> prefs.remove(AppSettingsKeys.keyFavoriteUris) }
                    }
                }
                emitAll(dao.observeAllUris().map { it.toHashSet() })
            }
            combine(baseFlow, roomFavoritesFlow) { settings, roomFavs ->
                if (settings.favoriteUris.isEmpty()) {
                    settings.copy(favoriteUris = roomFavs)
                } else {
                    settings.copy(favoriteUris = roomFavs + settings.favoriteUris)
                }
            }
        }
        combine(
            withFavorites,
            safeDataFlow.map { it[AppSettingsKeys.keyPersistedShowHidden] ?: false },
            _sessionShowHiddenFolders,
            isPrivacyUnlockedFlow
        ) { settings, persistedShowHidden, sessionShowHidden, isPrivacyUnlocked ->
            val effectiveHidden = when (settings.hiddenFoldersAutoHidePolicy) {
                HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY ->
                    (persistedShowHidden || sessionShowHidden) &&
                        settings.isHiddenFoldersFeatureEnabled &&
                        (!settings.requirePrivacyAuth || isPrivacyUnlocked)
                HiddenFoldersAutoHidePolicy.ON_COMPLETELY_CLOSED,
                HiddenFoldersAutoHidePolicy.ON_BACKGROUND ->
                    sessionShowHidden && settings.isHiddenFoldersFeatureEnabled
            }
            settings.copy(showHiddenFolders = effectiveHidden)
        }
    }

    /** Emits `null` until the first persisted DataStore snapshot has loaded. */
    val loadedSettingsState: StateFlow<AppSettings?> = settingsFlow.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    val settingsState: StateFlow<AppSettings> = settingsFlow.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings()
    )

    /**
     * Suspends until the first persisted DataStore snapshot has loaded.
     * Prefer this over `settingsState.value` in background workers, startup maintenance,
     * and one-shot repository/export calls to avoid cold-start default races.
     */
    suspend fun awaitLoadedSettings(): AppSettings = settingsFlow.first()

    /**
     * Deferred one-time reconciliation between DataStore folder tag overrides and Room `folder_tag_overrides`.
     * Invoked off the cold-start critical path so `AppSettingsPreferences` does not open Room eagerly at init.
     */
    suspend fun syncFolderTagsToRoomIfNeeded() {
        val dao = resolveFolderTagDao() ?: return
        runCatching {
            val roomRows = dao.getAll()
            val dsMap = safeDataFlow.first().let(AppSettingsPrefsCodec::mapPreferences).manualFolderTagSets
            if (roomRows.isEmpty() && dsMap.isNotEmpty()) {
                dao.updateBatchOverrides(
                    upserts = dsMap.map { (bucketId, tags) ->
                        FolderTagOverrideEntity(
                            bucketId = bucketId,
                            tagsCsv = tags.joinToString(",") { it.name }
                        )
                    },
                    deletes = emptyList()
                )
            } else if (roomRows.isNotEmpty() && dsMap.isEmpty()) {
                val hydrated = buildMap {
                    roomRows.forEach { row ->
                        val parsed = row.tagsCsv.split(',')
                            .mapNotNull { name -> runCatching { FolderMediaTag.valueOf(name.trim()) }.getOrNull() }
                            .toSet()
                        if (parsed.isNotEmpty()) put(row.bucketId, parsed)
                    }
                }
                if (hydrated.isNotEmpty()) {
                    context.appSettingsDataStore.edit { prefs ->
                        prefs[AppSettingsKeys.keyManualFolderTags] = AppSettingsPrefsCodec.serializeManualFolderTagSets(hydrated)
                    }
                }
            }
        }
    }

    override fun getManualFolderTags(): Map<String, FolderMediaTag> {
        return settingsState.value.manualFolderTags
    }

    override fun getManualFolderTagSets(): Map<String, Set<FolderMediaTag>> {
        return settingsState.value.manualFolderTagSets
    }


    suspend fun applyBackupSnapshot( restored: AppSettings, mergeCollections: Boolean ) = applyBackupSnapshotImpl(restored, mergeCollections)

    suspend fun setHasCompletedSetup(completed: Boolean) = setHasCompletedSetupImpl(completed)
    suspend fun setHasCompletedAppCacheThumbPurgeV1(completed: Boolean) = setHasCompletedAppCacheThumbPurgeV1Impl(completed)
    suspend fun applyWizardDefaults() = applyWizardDefaultsImpl()
    suspend fun setAiModelSelectionAuto(auto: Boolean) = setAiModelSelectionAutoImpl(auto)
    suspend fun setPreferredAiModelForCapability(capabilityId: String, modelId: String?) = setPreferredAiModelForCapabilityImpl(capabilityId, modelId)
    suspend fun setAllowMobileDataTransfers(allow: Boolean) = setAllowMobileDataTransfersImpl(allow)
    suspend fun setAutoTagNewPhotosWhenCharging(enabled: Boolean) = setAutoTagNewPhotosWhenChargingImpl(enabled)
    suspend fun setIdleScreenshotOcrIndexingEnabled(enabled: Boolean) = setIdleScreenshotOcrIndexingEnabledImpl(enabled)
    suspend fun setAutoStripGpsSerialsOnShare(enabled: Boolean) = setAutoStripGpsSerialsOnShareImpl(enabled)
    suspend fun setAllowByokCloudAi(allow: Boolean) = setAllowByokCloudAiImpl(allow)
    suspend fun setHardBlockCloudAi(blocked: Boolean) = setHardBlockCloudAiImpl(blocked)
    suspend fun setCustomExportTreeUri(uri: String?, displayName: String? = null) = setCustomExportTreeUriImpl(uri, displayName)
    suspend fun resetExportDestinationToDefault() = resetExportDestinationToDefaultImpl()
    suspend fun setExportFilenameTemplate(template: String) = setExportFilenameTemplateImpl(template)
    suspend fun setExportCollisionRule(rule: ExportCollisionRule) = setExportCollisionRuleImpl(rule)
    suspend fun setAutoUploadExportsEnabled(enabled: Boolean) = setAutoUploadExportsEnabledImpl(enabled)
    suspend fun setAutoUploadTargetServiceId(serviceId: String?) = setAutoUploadTargetServiceIdImpl(serviceId)
    suspend fun setAutoUploadRemotePath(remotePath: String) = setAutoUploadRemotePathImpl(remotePath)
    suspend fun setRequirePrivacyAuth(required: Boolean) = setRequirePrivacyAuthImpl(required)
    suspend fun setManualFolderTag(bucketId: String, tag: FolderMediaTag?) = setManualFolderTagImpl(bucketId, tag)
    suspend fun setManualFolderTags(bucketId: String, tags: Set<FolderMediaTag>) = setManualFolderTagsImpl(bucketId, tags)
    suspend fun setManualFolderTagsBatch(bucketIds: Collection<String>, tags: Set<FolderMediaTag>) = setManualFolderTagsBatchImpl(bucketIds, tags)
    suspend fun setFolderMediaTypeFilter(tag: FolderMediaTag?) = setFolderMediaTypeFilterImpl(tag)
    suspend fun setGroupFoldersByMediaType(grouped: Boolean) = setGroupFoldersByMediaTypeImpl(grouped)
    suspend fun addNomediaSafTree(treeUri: String) = addNomediaSafTreeImpl(treeUri)
    suspend fun setCollapseSystemAudioFolders(collapse: Boolean) = setCollapseSystemAudioFoldersImpl(collapse)
    suspend fun setCollapseNestedFolderTrees(collapse: Boolean) = setCollapseNestedFolderTreesImpl(collapse)
    suspend fun setSubfolderGroupingMaxDepth(depth: Int) = setSubfolderGroupingMaxDepthImpl(depth)
    suspend fun setFolderDetailSubfolderLayout(layout: com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout) = setFolderDetailSubfolderLayoutImpl(layout)
    suspend fun setSaveTransferConversionHistory(enabled: Boolean) = setSaveTransferConversionHistoryImpl(enabled)
    suspend fun setExcludePrivateHiddenFromHistory(exclude: Boolean) = setExcludePrivateHiddenFromHistoryImpl(exclude)
    suspend fun groupFoldersUnderParent(name: String, bucketIds: Collection<String>) = groupFoldersUnderParentImpl(name, bucketIds)
    suspend fun ungroupFolders(parentGroupName: String) = ungroupFoldersImpl(parentGroupName)
    suspend fun togglePinnedFolder(bucketId: String) = togglePinnedFolderImpl(bucketId)
    suspend fun setPinnedFolders(bucketIds: Collection<String>, pinned: Boolean) = setPinnedFoldersImpl(bucketIds, pinned)
    suspend fun toggleFavoriteUri(uriString: String) = toggleFavoriteUriImpl(uriString)
    suspend fun setFavoriteUris(uriStrings: Collection<String>, favorite: Boolean) = setFavoriteUrisImpl(uriStrings, favorite)
    suspend fun setCustomFolderCover(bucketId: String, coverUriString: String?) = setCustomFolderCoverImpl(bucketId, coverUriString)
    suspend fun setShowAllFeatures(showAll: Boolean) = setShowAllFeaturesImpl(showAll)
    suspend fun setFeatureEnabled(feature: AppFeature, enabled: Boolean) = setFeatureEnabledImpl(feature, enabled)
    suspend fun setFeatureGroupEnabled(features: Collection<AppFeature>, enabled: Boolean) = setFeatureGroupEnabledImpl(features, enabled)
    suspend fun setFeatureIdEnabled(featureId: String, enabled: Boolean) = setFeatureIdEnabledImpl(featureId, enabled)
    suspend fun setFeatureIdsEnabled(featureIds: Collection<String>, enabled: Boolean) = setFeatureIdsEnabledImpl(featureIds, enabled)
    suspend fun resetHiddenFeatures() = resetHiddenFeaturesImpl()
    suspend fun setDefaultStartDestination(destination: String) = setDefaultStartDestinationImpl(destination)
    suspend fun setAppThemeMode(mode: AppThemeMode) = setAppThemeModeImpl(mode)
    suspend fun setExplorerBackScrollBehavior(behavior: ExplorerBackScrollBehavior) = setExplorerBackScrollBehaviorImpl(behavior)
    suspend fun setMusicVisualizerStyle(styleName: String) = setMusicVisualizerStyleImpl(styleName)
    suspend fun setMusicReplayGainMode(modeName: String) = setMusicReplayGainModeOnlyImpl(modeName)
    suspend fun setMusicCrossfadeSeconds(seconds: Int) = setMusicCrossfadeSecondsOnlyImpl(seconds)
    suspend fun setAudiobookSmartRewindMode(mode: AudiobookSmartRewindMode) = setAudiobookSmartRewindModeImpl(mode)
    suspend fun setAudiobookSleepTimerDefaultPreset(preset: String) = setAudiobookSleepTimerDefaultPresetImpl(preset)
    suspend fun setAudiobookSleepFadeOutEnabled(enabled: Boolean) = setAudiobookSleepFadeOutEnabledImpl(enabled)
    suspend fun setAudiobookSleepChimeEnabled(enabled: Boolean) = setAudiobookSleepChimeEnabledImpl(enabled)
    suspend fun setAudiobookShakeToExtendEnabled(enabled: Boolean) = setAudiobookShakeToExtendEnabledImpl(enabled)
    suspend fun setAudiobookShakeSensitivity(sensitivity: String) = setAudiobookShakeSensitivityImpl(sensitivity)
    suspend fun setAudiobookFaceDownPauseEnabled(enabled: Boolean) = setAudiobookFaceDownPauseEnabledImpl(enabled)
    suspend fun setAudiobookFaceDownAutoResumeEnabled(enabled: Boolean) = setAudiobookFaceDownAutoResumeEnabledImpl(enabled)
    suspend fun setSkipSilenceThresholdMode(mode: SkipSilenceThresholdMode) = setSkipSilenceThresholdModeImpl(mode)
    suspend fun setDefaultSyncConflictPolicy(policyName: String) = setDefaultSyncConflictPolicyImpl(policyName)
    suspend fun setTransferHistoryRetentionDays(days: Int) = setTransferHistoryRetentionDaysImpl(days)
    suspend fun setRemoteAiReadTimeoutSec(seconds: Int) = setRemoteAiReadTimeoutSecImpl(seconds)
    suspend fun setRemoteAiTierPreference(pref: RemoteAiTierPreference) = setRemoteAiTierPreferenceImpl(pref)
    suspend fun setDrawerSectionOrder(sectionIds: List<String>) = setDrawerSectionOrderImpl(sectionIds)
    suspend fun setDrawerSubItemOrder(groupId: String, itemIds: List<String>) = setDrawerSubItemOrderImpl(groupId, itemIds)
    suspend fun setDrawerGroupExpanded(groupId: String, expanded: Boolean) = setDrawerGroupExpandedImpl(groupId, expanded)
    suspend fun toggleDrawerGroupExpanded(groupId: String) = toggleDrawerGroupExpandedImpl(groupId)
    suspend fun resetNavigationOrder() = resetNavigationOrderImpl()
    suspend fun setViewMode(mode: GalleryViewMode) = setViewModeImpl(mode)
    suspend fun toggleViewMode() = toggleViewModeImpl()
    fun setSessionShowHiddenFolders(show: Boolean) = setSessionShowHiddenFoldersImpl(show)
    fun resetSessionHiddenFolders() = resetSessionHiddenFoldersImpl()
    suspend fun setShowHiddenFolders(show: Boolean) = setShowHiddenFoldersImpl(show)
    suspend fun setHiddenFoldersAutoHidePolicy(policy: HiddenFoldersAutoHidePolicy) = setHiddenFoldersAutoHidePolicyImpl(policy)
    suspend fun setLanGalleryVisibilityPolicy(policy: LanGalleryVisibilityPolicy) = setLanGalleryVisibilityPolicyImpl(policy)
    suspend fun setShowUnlockedLanFolders(show: Boolean) = setShowUnlockedLanFoldersImpl(show)
    suspend fun setVideoControlsAutoHideSeconds(seconds: Int) = setVideoControlsAutoHideSecondsImpl(seconds)
    suspend fun setOpenedMediaBrightnessMode(mode: OpenedMediaBrightnessMode) = setOpenedMediaBrightnessModeImpl(mode)
    suspend fun setOpenedMediaCustomBrightnessPercent(percent: Int) = setOpenedMediaCustomBrightnessPercentImpl(percent)
    suspend fun setRememberedViewerBrightnessPercent(percent: Int) = setRememberedViewerBrightnessPercentImpl(percent)
    suspend fun setVideoHorizontalDragSeekEnabled(enabled: Boolean) = setVideoHorizontalDragSeekEnabledImpl(enabled)
    suspend fun setAllowVolumeKeyBoostOver100(enabled: Boolean) = setAllowVolumeKeyBoostOver100Impl(enabled)
    suspend fun setFilterMode(mode: FolderFilterMode) = setFilterModeImpl(mode)
    suspend fun setFolderVisibilityInCurrentMode(bucketId: String, visible: Boolean) = setFolderVisibilityInCurrentModeImpl(bucketId, visible)
    suspend fun excludeFoldersBatch(bucketIds: Collection<String>) = excludeFoldersBatchImpl(bucketIds)
    suspend fun restoreExcludedFolders(bucketIds: Collection<String>) = restoreExcludedFoldersImpl(bucketIds)
    suspend fun setProtectedFolder(bucketId: String, isProtected: Boolean) = setProtectedFolderImpl(bucketId, isProtected)
    suspend fun setProtectedFoldersBatch(bucketIds: Collection<String>, isProtected: Boolean) = setProtectedFoldersBatchImpl(bucketIds, isProtected)
    suspend fun resetFolderFilters() = resetFolderFiltersImpl()
    suspend fun setFolderGridColumns(columns: Int) = setFolderGridColumnsImpl(columns)
    suspend fun setMediaGridColumns(columns: Int) = setMediaGridColumnsImpl(columns)
    suspend fun setGridColumns(columns: Int) = setGridColumnsImpl(columns)
    suspend fun setThumbnailFitMode(mode: ThumbnailFitMode) = setThumbnailFitModeImpl(mode)
    suspend fun toggleThumbnailFitMode() = toggleThumbnailFitModeImpl()
    suspend fun setSortOption(option: GallerySortOption) = setSortOptionImpl(option)
    suspend fun setRecycleBinEnabled(enabled: Boolean) = setRecycleBinEnabledImpl(enabled)
    suspend fun setRecycleBinRetentionDays(days: Int) = setRecycleBinRetentionDaysImpl(days)

    suspend fun setDefaultVideoCodec(codec: VideoCodecOption) = setDefaultVideoCodecImpl(codec)
    suspend fun setDefaultAudioCodec(codec: AudioCodecOption) = setDefaultAudioCodecImpl(codec)
    suspend fun setDefaultImageFormat(format: ImageOutputFormat) = setDefaultImageFormatImpl(format)
    suspend fun setStrictSizeCapDefault(strict: Boolean) = setStrictSizeCapDefaultImpl(strict)
    suspend fun setSaveSmartShareToGalleryDefault(save: Boolean) = setSaveSmartShareToGalleryDefaultImpl(save)
    suspend fun setEnableCustomFfmpegConsole(enabled: Boolean) = setEnableCustomFfmpegConsoleImpl(enabled)
    suspend fun setDefaultPlayerEngine(pref: PlayerEnginePreference) = setDefaultPlayerEngineImpl(pref)
    suspend fun setAutoPipEnabled(enabled: Boolean) = setAutoPipEnabledImpl(enabled)
    suspend fun setBackgroundAudioEnabled(enabled: Boolean) = setBackgroundAudioEnabledImpl(enabled)
    suspend fun setMidiSoundFont(localPath: String, displayName: String) = setMidiSoundFontImpl(localPath, displayName)
    suspend fun clearMidiSoundFont() = clearMidiSoundFontImpl()
    suspend fun importMidiSoundFontFromUri(uri: Uri, displayName: String?): Result<String> = importMidiSoundFontFromUriImpl(uri, displayName)
    suspend fun setScanExactDuplicatesDefault(enabled: Boolean) = setScanExactDuplicatesDefaultImpl(enabled)
    suspend fun setScanSimilarPhotosDefault(enabled: Boolean) = setScanSimilarPhotosDefaultImpl(enabled)
    suspend fun setScanCorruptFilesDefault(enabled: Boolean) = setScanCorruptFilesDefaultImpl(enabled)
    suspend fun setDeepCorruptDecodeDefault(enabled: Boolean) = setDeepCorruptDecodeDefaultImpl(enabled)
    suspend fun setDefaultDuplicateStrategy(strategy: DuplicateSelectionStrategy) = setDefaultDuplicateStrategyImpl(strategy)
    suspend fun setExplorerOpenTabs(raw: String, activeIndex: Int) = setExplorerOpenTabsImpl(raw, activeIndex)
    suspend fun setExplorerHomeTabs(raw: String) = setExplorerHomeTabsImpl(raw)
    suspend fun setExplorerBookmarks(raw: String) = setExplorerBookmarksImpl(raw)
    suspend fun setExplorerSafMounts(raw: String) = setExplorerSafMountsImpl(raw)
    suspend fun setExplorerViewMode(mode: String) = setExplorerViewModeImpl(mode)
    suspend fun setExplorerSort(field: String, ascending: Boolean, foldersFirst: Boolean) = setExplorerSortImpl(field, ascending, foldersFirst)
    suspend fun setExplorerShowHiddenFiles(show: Boolean) = setExplorerShowHiddenFilesImpl(show)
    suspend fun setExplorerRemoteThumbMode(mode: String) = setExplorerRemoteThumbModeImpl(mode)
    suspend fun setThumbnailsRootFolderPath(path: String) = setThumbnailsRootFolderPathImpl(path)
    suspend fun setExplorerShowThumbnails(enabled: Boolean) = setExplorerShowThumbnailsImpl(enabled)
    suspend fun setGenerateHashesWithThumbnails(enabled: Boolean) = setGenerateHashesWithThumbnailsImpl(enabled)
    suspend fun setThumbHashScopeMode(mode: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashScopeMode) = setThumbHashScopeModeImpl(mode)
    suspend fun setThumbHashFullReadThreshold(threshold: com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold) = setThumbHashFullReadThresholdImpl(threshold)
    suspend fun setDefaultSyncUseHashVerification(enabled: Boolean) = setDefaultSyncUseHashVerificationImpl(enabled)
    suspend fun setDefaultSyncIgnoreDuplicateHashFiles(enabled: Boolean) = setDefaultSyncIgnoreDuplicateHashFilesImpl(enabled)
    suspend fun setDefaultSameNameDifferentHashPolicy(policyName: String) = setDefaultSameNameDifferentHashPolicyImpl(policyName)
    suspend fun setExplorerEnableShizuku(enabled: Boolean) = setExplorerEnableShizukuImpl(enabled)
    suspend fun setExplorerEnableRoot(enabled: Boolean) = setExplorerEnableRootImpl(enabled)
    suspend fun setCryptomatorBookmarksRaw(raw: String) = setCryptomatorBookmarksRawImpl(raw)
    suspend fun setRenamePresetsRaw(raw: String) = setRenamePresetsRawImpl(raw)
    suspend fun setExternalAutomationEnabled(enabled: Boolean) = setExternalAutomationEnabledImpl(enabled)
    suspend fun setAutomationAllowSyncPair(enabled: Boolean) = setAutomationAllowSyncPairImpl(enabled)
    suspend fun setAutomationAllowAiWorkflow(enabled: Boolean) = setAutomationAllowAiWorkflowImpl(enabled)
    suspend fun setAutomationAllowLocalServer(enabled: Boolean) = setAutomationAllowLocalServerImpl(enabled)
    suspend fun setLanServerScopedRootPath(path: String) = setLanServerScopedRootPathImpl(path)
    suspend fun setLanServerEnableFtp(enabled: Boolean) = setLanServerEnableFtpImpl(enabled)
    suspend fun setLanServerFtpPort(port: Int) = setLanServerFtpPortImpl(port)
    suspend fun setLanServerRequireFtpsTls(requireTls: Boolean) = setLanServerRequireFtpsTlsImpl(requireTls)
    suspend fun setLanServerEnableWebDav(enabled: Boolean) = setLanServerEnableWebDavImpl(enabled)
    suspend fun setLanServerWebDavPort(port: Int) = setLanServerWebDavPortImpl(port)
    suspend fun setLanServerEnableSmb(enabled: Boolean) = setLanServerEnableSmbImpl(enabled)
    suspend fun setLanServerSmbPort(port: Int) = setLanServerSmbPortImpl(port)
    suspend fun setLanServerSmbShareName(name: String) = setLanServerSmbShareNameImpl(name)
    suspend fun setLanServerReadOnly(readOnly: Boolean) = setLanServerReadOnlyImpl(readOnly)
    suspend fun setLanServerRequireAuth(requireAuth: Boolean) = setLanServerRequireAuthImpl(requireAuth)
    suspend fun setLanServerAllowAnonymousRead(allowAnonymous: Boolean) = setLanServerAllowAnonymousReadImpl(allowAnonymous)
    suspend fun setLanServerIdleTimeoutMinutes(minutes: Int) = setLanServerIdleTimeoutMinutesImpl(minutes)
    suspend fun setLanServerRootPortForwarding(enabled: Boolean) = setLanServerRootPortForwardingImpl(enabled)
    suspend fun setMusicAllowedFolderBuckets(buckets: Set<String>) = setMusicAllowedFolderBucketsImpl(buckets)
    suspend fun toggleMusicAllowedFolderBucket(bucketId: String) = toggleMusicAllowedFolderBucketImpl(bucketId)
    suspend fun setMusicArtistHidden(artist: String, hidden: Boolean) = setMusicArtistHiddenImpl(artist, hidden)
    suspend fun setMusicAlbumHidden(albumKey: String, hidden: Boolean) = setMusicAlbumHiddenImpl(albumKey, hidden)
    suspend fun setMusicSourceFilter(sourceFilter: String) = setMusicSourceFilterImpl(sourceFilter)
    suspend fun setMusicSurfaceGroupByGenre(groupByGenre: Boolean) = setMusicSurfaceGroupByGenreImpl(groupByGenre)
    suspend fun setNavidromeWifiStreamQuality(qualityKey: String) = setNavidromeWifiStreamQualityImpl(qualityKey)
    suspend fun setNavidromeRemoteStreamQuality(qualityKey: String) = setNavidromeRemoteStreamQualityImpl(qualityKey)
    suspend fun setStreamReadAheadBufferSec(seconds: Int) = setStreamReadAheadBufferSecImpl(seconds)
    suspend fun setNavidromeOfflineCacheCapGb(capGb: Int) = setNavidromeOfflineCacheCapGbImpl(capGb)
    suspend fun setJellyfinRemoteMaxBitrateMbps(mbps: Int) = setJellyfinRemoteMaxBitrateMbpsImpl(mbps)
    suspend fun setJellyfinRemoteMaxResolutionHeight(height: Int) = setJellyfinRemoteMaxResolutionHeightImpl(height)
    suspend fun setJellyfinOfflineCacheCapGb(capGb: Int) = setJellyfinOfflineCacheCapGbImpl(capGb)
    suspend fun setAudiobookshelfOfflineCacheCapGb(capGb: Int) = setAudiobookshelfOfflineCacheCapGbImpl(capGb)
    suspend fun setPodcastAutoDownloadOnWifi(enabled: Boolean) = setPodcastAutoDownloadOnWifiImpl(enabled)
    suspend fun setPodcastAutoDownloadRequiresCharging(enabled: Boolean) = setPodcastAutoDownloadRequiresChargingImpl(enabled)
    suspend fun setPodcastPrunePlayedAfterHours(hours: Int) = setPodcastPrunePlayedAfterHoursImpl(hours)
    suspend fun setPodcastRefreshIntervalHours(hours: Int) = setPodcastRefreshIntervalHoursImpl(hours)
    suspend fun setRadioHeadsetPauseBehavior(behavior: RadioHeadsetPauseBehavior) = setRadioHeadsetPauseBehaviorImpl(behavior)
    suspend fun setRadioHideStationLogos(hide: Boolean) = setRadioHideStationLogosImpl(hide)
    suspend fun saveVolumeBoosterConfig(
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
    ) = saveVolumeBoosterConfigImpl(
        boostPercent = boostPercent,
        maxCapPercent = maxCapPercent,
        curveName = curveName,
        boostExternalApps = boostExternalApps,
        antiClipLimiterEnabled = antiClipLimiterEnabled,
        autoResetOnHeadsetConnect = autoResetOnHeadsetConnect,
        perOutputBoostMemoryEnabled = perOutputBoostMemoryEnabled,
        savedPerOutputJson = savedPerOutputJson,
        safetyWarningAccepted = safetyWarningAccepted,
        highCapWarningAccepted = highCapWarningAccepted,
        lastNonZeroBoostPercent = lastNonZeroBoostPercent,
        levelerMode = levelerMode,
        lastActiveLevelerMode = lastActiveLevelerMode,
        levelerStrengthPercent = levelerStrengthPercent,
        voiceClarityLift = voiceClarityLift,
        autoEnableLevelerForInAppVideos = autoEnableLevelerForInAppVideos,
        levelerExcludedPackages = levelerExcludedPackages
    )
    suspend fun setShowVideosInAndroidAuto(enabled: Boolean) = setShowVideosInAndroidAutoImpl(enabled)
    suspend fun setAutoVoiceFocusInCar(enabled: Boolean) = setAutoVoiceFocusInCarImpl(enabled)
    suspend fun setIncludeUnlockedHiddenInAndroidAuto(enabled: Boolean) = setIncludeUnlockedHiddenInAndroidAutoImpl(enabled)
    suspend fun resetMusicCatalogScope() = resetMusicCatalogScopeImpl()
    suspend fun saveMusicDspState( userPresetsJson: String, outputProfilesJson: String, autoOutputProfilesEnabled: Boolean, perBtDeviceProfiles: Boolean, replayGainMode: String, replayGainPreventClipping: Boolean, softLimiterEnabled: Boolean, crossfadeSeconds: Int, smoothPauseResumeFade: Boolean, peqEnabled: Boolean = false, peqBandsJson: String = "[]", peqPreampDb: Float = 0f, bs2bPreset: String = "OFF", bs2bCutoffHz: Int = 700, bs2bFeedDb: Float = 4.5f, bitPerfectUsbDacEnabled: Boolean = false ) = saveMusicDspStateImpl(userPresetsJson, outputProfilesJson, autoOutputProfilesEnabled, perBtDeviceProfiles, replayGainMode, replayGainPreventClipping, softLimiterEnabled, crossfadeSeconds, smoothPauseResumeFade, peqEnabled, peqBandsJson, peqPreampDb, bs2bPreset, bs2bCutoffHz, bs2bFeedDb, bitPerfectUsbDacEnabled)
    suspend fun setMusicPlayerSkin(skinName: String) = setMusicPlayerSkinImpl(skinName)
    suspend fun setMusicHeadsetButtonActions( doublePress: String, triplePress: String, longPress: String ) = setMusicHeadsetButtonActionsImpl(doublePress, triplePress, longPress)
    suspend fun setPdfColorTheme(theme: String) = setPdfColorThemeImpl(theme)
    suspend fun setComicReadingMode(mode: String) = setComicReadingModeImpl(mode)
    suspend fun setComicTrimWhitespace(enabled: Boolean) = setComicTrimWhitespaceImpl(enabled)
    suspend fun setEpubTheme(theme: String) = setEpubThemeImpl(theme)
    suspend fun setEpubFontFamily(family: String) = setEpubFontFamilyImpl(family)
    suspend fun setEpubFontSizeSp(sizeSp: Int) = setEpubFontSizeSpImpl(sizeSp)
    suspend fun setEpubLineHeightMultiplier(multiplier: Float) = setEpubLineHeightMultiplierImpl(multiplier)
    suspend fun setEpubMarginDp(marginDp: Int) = setEpubMarginDpImpl(marginDp)
    suspend fun setScopeEligibleFoldersOnly(scope: FolderVisibilityScope, enabled: Boolean) = setScopeEligibleFoldersOnlyImpl(scope, enabled)
    suspend fun setProCameraPresetsJson(json: String) = setProCameraPresetsJsonImpl(json)
    suspend fun setPhotoScanStickyDateIso(dateIso: String) = setPhotoScanStickyDateIsoImpl(dateIso)
    suspend fun setUnattendedPqPublicKey(publicKeyBase64: String, keyIdHex: String, createdAtMs: Long) = setUnattendedPqPublicKeyImpl(publicKeyBase64, keyIdHex, createdAtMs)
    suspend fun clearUnattendedPqPublicKey() = clearUnattendedPqPublicKeyImpl()
    suspend fun setUnattendedAutoBackupIntervalHours(hours: Int) = setUnattendedAutoBackupIntervalHoursImpl(hours)
    suspend fun setUnattendedAutoBackupTree(treeUri: String, label: String) = setUnattendedAutoBackupTreeImpl(treeUri, label)
    suspend fun setUnattendedAutoBackupIncludeCredentials(include: Boolean) = setUnattendedAutoBackupIncludeCredentialsImpl(include)
    suspend fun setUnattendedAutoBackupLastRunAtMs(timestampMs: Long) = setUnattendedAutoBackupLastRunAtMsImpl(timestampMs)
    suspend fun setApkBackupDestination(mountId: String, folderPath: String, folderLabel: String) = setApkBackupDestinationImpl(mountId, folderPath, folderLabel)
    suspend fun setApkBackupFolderLayout(layout: com.danielsapps.suite1337.core.system.appbackup.ApkBackupFolderLayout) = setApkBackupFolderLayoutImpl(layout)
    suspend fun setApkAutoBackupMode(mode: com.danielsapps.suite1337.core.system.appbackup.ApkAutoBackupMode) = setApkAutoBackupModeImpl(mode)
    suspend fun setApkBackupVersionsToKeep(keep: com.danielsapps.suite1337.core.system.appbackup.ApkBackupVersionsToKeep) = setApkBackupVersionsToKeepImpl(keep)
    suspend fun setApkBackupIncludeObb(include: Boolean) = setApkBackupIncludeObbImpl(include)
    suspend fun setApkBackupIncludeExternalData(include: Boolean) = setApkBackupIncludeExternalDataImpl(include)
    suspend fun setApkBackupIncludeRootData(include: Boolean) = setApkBackupIncludeRootDataImpl(include)
    suspend fun setApkBackupRequireWifiForRemote(requireWifi: Boolean) = setApkBackupRequireWifiForRemoteImpl(requireWifi)
    suspend fun toggleApkBackupStarredPackage(packageName: String) = toggleApkBackupStarredPackageImpl(packageName)
    suspend fun setPermissionWatcherSilentAlertsEnabled(enabled: Boolean) = setPermissionWatcherSilentAlertsEnabledImpl(enabled)
    suspend fun setKeepassClipboardClearSeconds(seconds: Int) = setKeepassClipboardClearSecondsImpl(seconds)
    suspend fun setKeepassAutofillEnabled(enabled: Boolean) = setKeepassAutofillEnabledImpl(enabled)
    suspend fun setKeepassVaultBookmarksJson(json: String) = setKeepassVaultBookmarksJsonImpl(json)
    suspend fun setNotepadSavedMacrosJson(json: String) = setNotepadSavedMacrosJsonImpl(json)
    suspend fun setNotepadAutoTrimTrailingWhitespaceOnSave(enabled: Boolean) = setNotepadAutoTrimTrailingWhitespaceOnSaveImpl(enabled)
    suspend fun setNotepadTabWidth(width: Int) = setNotepadTabWidthImpl(width)

    companion object {
        internal fun resolveRestoredHiddenFeatures(restoredHidden: Set<String>, restoredShowAllFeatures: Boolean): Set<String> = AppSettingsPrefsCodec.resolveRestoredHiddenFeatures(restoredHidden, restoredShowAllFeatures)
        internal fun serializeOrderedList(entries: List<String>): String = AppSettingsPrefsCodec.serializeOrderedList(entries)
        internal fun parseOrderedList(raw: String?): List<String> = AppSettingsPrefsCodec.parseOrderedList(raw)
        internal fun serializeSubItemOrders(map: Map<String, List<String>>): String = AppSettingsPrefsCodec.serializeSubItemOrders(map)
        internal fun parseSubItemOrders(raw: String?): Map<String, List<String>> = AppSettingsPrefsCodec.parseSubItemOrders(raw)
        internal fun parseManualFolderTagSets(entries: Set<String>): Map<String, Set<FolderMediaTag>> = AppSettingsPrefsCodec.parseManualFolderTagSets(entries)
        internal fun serializeManualFolderTagSets(map: Map<String, Set<FolderMediaTag>>): Set<String> = AppSettingsPrefsCodec.serializeManualFolderTagSets(map)
        internal fun parseManualFolderTags(entries: Set<String>): Map<String, FolderMediaTag> = AppSettingsPrefsCodec.parseManualFolderTags(entries)
        internal fun serializeManualFolderTags(map: Map<String, FolderMediaTag>): Set<String> = AppSettingsPrefsCodec.serializeManualFolderTags(map)
        internal fun parseKeyValueMap(entries: Set<String>): Map<String, String> = AppSettingsPrefsCodec.parseKeyValueMap(entries)
        internal fun serializeKeyValueMap(map: Map<String, String>): Set<String> = AppSettingsPrefsCodec.serializeKeyValueMap(map)
        internal fun mergeDelimitedByFirstField(existingRaw: String, incomingRaw: String): String = AppSettingsPrefsCodec.mergeDelimitedByFirstField(existingRaw, incomingRaw)
    }
}
