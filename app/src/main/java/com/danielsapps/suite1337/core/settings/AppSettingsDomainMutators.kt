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

    // ---- Setup Wizard ----
internal suspend fun AppSettingsPreferences.setHasCompletedSetupImpl(completed: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyHasCompletedSetup] = completed }
    }

internal suspend fun AppSettingsPreferences.setHasCompletedAppCacheThumbPurgeV1Impl(completed: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyHasCompletedAppCacheThumbPurgeV1] = completed }
    }

internal suspend fun AppSettingsPreferences.applyWizardDefaultsImpl() {
        context.appSettingsDataStore.edit { prefs ->
            prefs.remove(AppSettingsKeys.keyCustomExportTreeUri)
            prefs.remove(AppSettingsKeys.keyCustomExportDisplayName)
            prefs[AppSettingsKeys.keyExportFilenameTemplate] = AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE
            prefs[AppSettingsKeys.keyExportCollisionRule] = ExportCollisionRule.AUTO_INCREMENT.name
            prefs[AppSettingsKeys.keyRecycleBinEnabled] = true
            prefs[AppSettingsKeys.keyAiModelSelectionAuto] = true
            prefs[AppSettingsKeys.keyAllowMobileDataTransfers] = true
            prefs[AppSettingsKeys.keyAutoTagNewPhotosWhenCharging] = false
            prefs[AppSettingsKeys.keyAllowByokCloudAi] = false
            prefs[AppSettingsKeys.keyHardBlockCloudAi] = false
            prefs[AppSettingsKeys.keyShowAllFeatures] = true
            prefs[AppSettingsKeys.keyHiddenFeatures] = emptySet()
            prefs[AppSettingsKeys.keyHasCompletedSetup] = true
        }
    }

    // ---- On-Device Local AI Preferences ----
internal suspend fun AppSettingsPreferences.setAiModelSelectionAutoImpl(auto: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAiModelSelectionAuto] = auto }
    }

internal suspend fun AppSettingsPreferences.setPreferredAiModelForCapabilityImpl(capabilityId: String, modelId: String?) {
        context.appSettingsDataStore.edit { prefs ->
            val current = AppSettingsPrefsCodec.parseKeyValueMap(prefs[AppSettingsKeys.keyPreferredAiModels].orEmpty()).toMutableMap()
            if (modelId.isNullOrBlank()) {
                current.remove(capabilityId)
            } else {
                current[capabilityId] = modelId
            }
            prefs[AppSettingsKeys.keyPreferredAiModels] = AppSettingsPrefsCodec.serializeKeyValueMap(current)
        }
    }

internal suspend fun AppSettingsPreferences.setAllowMobileDataTransfersImpl(allow: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAllowMobileDataTransfers] = allow }
    }

internal suspend fun AppSettingsPreferences.setAutoTagNewPhotosWhenChargingImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutoTagNewPhotosWhenCharging] = enabled }
    }

internal suspend fun AppSettingsPreferences.setIdleScreenshotOcrIndexingEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyIdleScreenshotOcrIndexing] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAutoStripGpsSerialsOnShareImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutoStripGpsSerialsOnShare] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAllowByokCloudAiImpl(allow: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAllowByokCloudAi] = allow }
    }

internal suspend fun AppSettingsPreferences.setHardBlockCloudAiImpl(blocked: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyHardBlockCloudAi] = blocked }
    }

    // ---- Export Paths & Filename Templates ----
internal suspend fun AppSettingsPreferences.setCustomExportTreeUriImpl(uri: String?, displayName: String?) {
        context.appSettingsDataStore.edit { prefs ->
            if (uri.isNullOrBlank()) {
                prefs.remove(AppSettingsKeys.keyCustomExportTreeUri)
                prefs.remove(AppSettingsKeys.keyCustomExportDisplayName)
            } else {
                prefs[AppSettingsKeys.keyCustomExportTreeUri] = uri
                if (!displayName.isNullOrBlank()) {
                    prefs[AppSettingsKeys.keyCustomExportDisplayName] = displayName
                } else {
                    prefs.remove(AppSettingsKeys.keyCustomExportDisplayName)
                }
            }
        }
    }

internal suspend fun AppSettingsPreferences.resetExportDestinationToDefaultImpl() {
        setCustomExportTreeUri(null, null)
    }

internal suspend fun AppSettingsPreferences.setExportFilenameTemplateImpl(template: String) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyExportFilenameTemplate] = template.trim()
                .ifBlank { AppSettings.DEFAULT_EXPORT_FILENAME_TEMPLATE }
        }
    }

internal suspend fun AppSettingsPreferences.setExportCollisionRuleImpl(rule: ExportCollisionRule) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyExportCollisionRule] = rule.name
        }
    }

internal suspend fun AppSettingsPreferences.setAutoUploadExportsEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutoUploadExportsEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAutoUploadTargetServiceIdImpl(serviceId: String?) {
        context.appSettingsDataStore.edit { prefs ->
            val clean = serviceId?.trim().orEmpty()
            if (clean.isEmpty()) {
                prefs.remove(AppSettingsKeys.keyAutoUploadTargetServiceId)
            } else {
                prefs[AppSettingsKeys.keyAutoUploadTargetServiceId] = clean
            }
        }
    }

internal suspend fun AppSettingsPreferences.setAutoUploadRemotePathImpl(remotePath: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAutoUploadRemotePath] = remotePath.trim() }
    }

    // ---- Privacy Lock & Manual Folder Tags ----
internal suspend fun AppSettingsPreferences.setRequirePrivacyAuthImpl(required: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRequirePrivacyAuth] = required }
    }

internal suspend fun AppSettingsPreferences.setManualFolderTagImpl(bucketId: String, tag: FolderMediaTag?) {
        setManualFolderTags(bucketId, if (tag == null) emptySet() else setOf(tag))
    }

internal suspend fun AppSettingsPreferences.setManualFolderTagsImpl(bucketId: String, tags: Set<FolderMediaTag>) {
        setManualFolderTagsBatch(listOf(bucketId), tags)
    }

internal suspend fun AppSettingsPreferences.setManualFolderTagsBatchImpl(bucketIds: Collection<String>, tags: Set<FolderMediaTag>) {
        if (bucketIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = AppSettingsPrefsCodec.parseManualFolderTagSets(prefs[AppSettingsKeys.keyManualFolderTags].orEmpty()).toMutableMap()
            bucketIds.forEach { bucketId ->
                if (tags.isEmpty()) {
                    current.remove(bucketId)
                } else {
                    current[bucketId] = tags
                }
            }
            prefs[AppSettingsKeys.keyManualFolderTags] = AppSettingsPrefsCodec.serializeManualFolderTagSets(current)
        }
        resolveFolderTagDao()?.let { dao ->
            runCatching {
                if (tags.isEmpty()) {
                    dao.updateBatchOverrides(upserts = emptyList(), deletes = bucketIds.toList())
                } else {
                    val csv = tags.joinToString(",") { it.name }
                    dao.updateBatchOverrides(
                        upserts = bucketIds.map { FolderTagOverrideEntity(bucketId = it, tagsCsv = csv) },
                        deletes = emptyList()
                    )
                }
            }
        }
    }

    // ---- Folder Media Type Bar, Grouping, Pins, Favorites & Custom Covers ----
internal suspend fun AppSettingsPreferences.setFolderMediaTypeFilterImpl(tag: FolderMediaTag?) {
        context.appSettingsDataStore.edit { prefs ->
            if (tag == null) {
                prefs.remove(AppSettingsKeys.keyFolderMediaTypeFilter)
            } else {
                prefs[AppSettingsKeys.keyFolderMediaTypeFilter] = tag.name
            }
        }
    }

internal suspend fun AppSettingsPreferences.setGroupFoldersByMediaTypeImpl(grouped: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyGroupFoldersByMediaType] = grouped }
    }

internal suspend fun AppSettingsPreferences.addNomediaSafTreeImpl(treeUri: String) {
        if (treeUri.isBlank()) return
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyNomediaSafTrees] = (prefs[AppSettingsKeys.keyNomediaSafTrees].orEmpty()) + treeUri
        }
    }

internal suspend fun AppSettingsPreferences.setCollapseSystemAudioFoldersImpl(collapse: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyCollapseSystemAudioFolders] = collapse }
    }

internal suspend fun AppSettingsPreferences.setCollapseNestedFolderTreesImpl(collapse: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyCollapseNestedFolderTrees] = collapse }
    }

internal suspend fun AppSettingsPreferences.setSubfolderGroupingMaxDepthImpl(depth: Int) {
        val clamped = depth.coerceIn(AppSettings.MIN_SUBFOLDER_GROUPING_DEPTH, AppSettings.MAX_SUBFOLDER_GROUPING_DEPTH)
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keySubfolderGroupingMaxDepth] = clamped }
    }

internal suspend fun AppSettingsPreferences.setFolderDetailSubfolderLayoutImpl(
    layout: com.danielsapps.suite1337.core.gallery.FolderDetailSubfolderLayout
) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyFolderDetailSubfolderLayout] = layout.name }
    }

internal suspend fun AppSettingsPreferences.setProCameraPresetsJsonImpl(json: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyProCameraPresetsJson] = json.ifBlank { "{}" }
        }
    }

internal suspend fun AppSettingsPreferences.setPhotoScanStickyDateIsoImpl(dateIso: String) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyPhotoScanStickyDateIso] = dateIso.trim()
        }
    }

internal suspend fun AppSettingsPreferences.setSaveTransferConversionHistoryImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keySaveTransferConversionHistory] = enabled }
    }

internal suspend fun AppSettingsPreferences.setExcludePrivateHiddenFromHistoryImpl(exclude: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyExcludePrivateHiddenFromHistory] = exclude }
    }

internal suspend fun AppSettingsPreferences.groupFoldersUnderParentImpl(name: String, bucketIds: Collection<String>) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || bucketIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val groups = FolderRollup.parseUserGroups(prefs[AppSettingsKeys.keyUserFolderGroups].orEmpty())
            val moving = bucketIds.toSet()
            val existing = groups.firstOrNull { it.name.equals(cleanName, ignoreCase = true) }
            val rebuilt = groups
                .filterNot { it === existing }
                .map { g -> g.copy(bucketIds = g.bucketIds - moving) }
            prefs[AppSettingsKeys.keyUserFolderGroups] = FolderRollup.serializeUserGroups(
                rebuilt + UserFolderGroup(existing?.name ?: cleanName, existing?.bucketIds.orEmpty() + moving)
            )
        }
    }

internal suspend fun AppSettingsPreferences.ungroupFoldersImpl(parentGroupName: String) {
        context.appSettingsDataStore.edit { prefs ->
            val groups = FolderRollup.parseUserGroups(prefs[AppSettingsKeys.keyUserFolderGroups].orEmpty())
                .filterNot { it.name.equals(parentGroupName.trim(), ignoreCase = true) }
            prefs[AppSettingsKeys.keyUserFolderGroups] = FolderRollup.serializeUserGroups(groups)
        }
    }

internal suspend fun AppSettingsPreferences.togglePinnedFolderImpl(bucketId: String) {
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyPinnedBuckets]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(bucketId)) {
                current.remove(bucketId)
            }
            prefs[AppSettingsKeys.keyPinnedBuckets] = current
        }
    }

internal suspend fun AppSettingsPreferences.setPinnedFoldersImpl(bucketIds: Collection<String>, pinned: Boolean) {
        if (bucketIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyPinnedBuckets]?.toMutableSet() ?: mutableSetOf()
            if (pinned) current.addAll(bucketIds) else current.removeAll(bucketIds.toSet())
            prefs[AppSettingsKeys.keyPinnedBuckets] = current
        }
    }

internal suspend fun AppSettingsPreferences.toggleFavoriteUriImpl(uriString: String) {
        val favDao = resolveFavoriteMediaDao()
        if (favDao != null) {
            if (favDao.isFavorite(uriString)) {
                favDao.deleteByUri(uriString)
            } else {
                favDao.insertAll(listOf(FavoriteMediaEntity(uri = uriString)))
            }
            return
        }
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyFavoriteUris]?.toMutableSet() ?: mutableSetOf()
            if (!current.add(uriString)) {
                current.remove(uriString)
            }
            prefs[AppSettingsKeys.keyFavoriteUris] = current
        }
    }

internal suspend fun AppSettingsPreferences.setFavoriteUrisImpl(uriStrings: Collection<String>, favorite: Boolean) {
        if (uriStrings.isEmpty()) return
        val favDao = resolveFavoriteMediaDao()
        if (favDao != null) {
            if (favorite) {
                val now = System.currentTimeMillis()
                favDao.insertAllChunked(uriStrings.distinct().map { FavoriteMediaEntity(uri = it, addedAtMs = now) })
            } else {
                favDao.deleteByUrisChunked(uriStrings.distinct())
            }
            return
        }
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyFavoriteUris]?.toMutableSet() ?: mutableSetOf()
            if (favorite) current.addAll(uriStrings) else current.removeAll(uriStrings.toSet())
            prefs[AppSettingsKeys.keyFavoriteUris] = current
        }
    }

internal suspend fun AppSettingsPreferences.setCustomFolderCoverImpl(bucketId: String, coverUriString: String?) {
        context.appSettingsDataStore.edit { prefs ->
            val current = AppSettingsPrefsCodec.parseKeyValueMap(prefs[AppSettingsKeys.keyCustomFolderCovers].orEmpty()).toMutableMap()
            if (coverUriString.isNullOrBlank()) {
                current.remove(bucketId)
            } else {
                current[bucketId] = coverUriString
            }
            prefs[AppSettingsKeys.keyCustomFolderCovers] = AppSettingsPrefsCodec.serializeKeyValueMap(current)
        }
    }

    // ---- Feature visibility ----
internal suspend fun AppSettingsPreferences.setShowAllFeaturesImpl(showAll: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyShowAllFeatures] = showAll }
    }

internal suspend fun AppSettingsPreferences.setFeatureEnabledImpl(feature: AppFeature, enabled: Boolean) {
        setFeatureGroupEnabled(listOf(feature), enabled)
    }

internal suspend fun AppSettingsPreferences.setFeatureGroupEnabledImpl(features: Collection<AppFeature>, enabled: Boolean) {
        if (features.isEmpty()) return
        setFeatureIdsEnabled(features.map { it.id }, enabled)
    }

internal suspend fun AppSettingsPreferences.setFeatureIdEnabledImpl(featureId: String, enabled: Boolean) {
        setFeatureIdsEnabled(listOf(featureId), enabled)
    }

internal suspend fun AppSettingsPreferences.setFeatureIdsEnabledImpl(featureIds: Collection<String>, enabled: Boolean) {
        if (featureIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val hidden = prefs[AppSettingsKeys.keyHiddenFeatures]?.toMutableSet() ?: mutableSetOf()
            featureIds.forEach { featureId ->
                if (enabled) hidden.remove(featureId) else hidden.add(featureId)
            }
            prefs[AppSettingsKeys.keyHiddenFeatures] = hidden
            if (!enabled) {
                prefs[AppSettingsKeys.keyShowAllFeatures] = false
            }
        }
    }

internal suspend fun AppSettingsPreferences.resetHiddenFeaturesImpl() {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyShowAllFeatures] = true
            prefs[AppSettingsKeys.keyHiddenFeatures] = emptySet()
        }
    }

    // ---- Navigation Drawer & Startup ----
internal suspend fun AppSettingsPreferences.setDefaultStartDestinationImpl(destination: String) {
        val clean = destination.trim().ifBlank { AppSettings.DEFAULT_START_DESTINATION }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyDefaultStartDestination] = clean }
    }

internal suspend fun AppSettingsPreferences.setDrawerSectionOrderImpl(sectionIds: List<String>) {
        context.appSettingsDataStore.edit { prefs ->
            val serialized = AppSettingsPrefsCodec.serializeOrderedList(sectionIds)
            if (serialized.isEmpty()) {
                prefs.remove(AppSettingsKeys.keyDrawerSectionOrder)
            } else {
                prefs[AppSettingsKeys.keyDrawerSectionOrder] = serialized
            }
        }
    }

internal suspend fun AppSettingsPreferences.setDrawerSubItemOrderImpl(groupId: String, itemIds: List<String>) {
        val cleanGroup = groupId.trim()
        if (cleanGroup.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = AppSettingsPrefsCodec.parseSubItemOrders(prefs[AppSettingsKeys.keyDrawerSubItemOrder]).toMutableMap()
            val cleanedItems = itemIds.mapNotNull { it.trim().takeIf(String::isNotEmpty) }.distinct()
            if (cleanedItems.isEmpty()) {
                current.remove(cleanGroup)
            } else {
                current[cleanGroup] = cleanedItems
            }
            val serialized = AppSettingsPrefsCodec.serializeSubItemOrders(current)
            if (serialized.isEmpty()) {
                prefs.remove(AppSettingsKeys.keyDrawerSubItemOrder)
            } else {
                prefs[AppSettingsKeys.keyDrawerSubItemOrder] = serialized
            }
        }
    }

internal suspend fun AppSettingsPreferences.setDrawerGroupExpandedImpl(groupId: String, expanded: Boolean) {
        val cleanGroup = groupId.trim()
        if (cleanGroup.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = (prefs[AppSettingsKeys.keyExpandedDrawerGroups] ?: AppSettings.DEFAULT_EXPANDED_DRAWER_GROUPS)
                .toMutableSet()
            if (expanded) current.add(cleanGroup) else current.remove(cleanGroup)
            prefs[AppSettingsKeys.keyExpandedDrawerGroups] = current
        }
    }

internal suspend fun AppSettingsPreferences.toggleDrawerGroupExpandedImpl(groupId: String) {
        val cleanGroup = groupId.trim()
        if (cleanGroup.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = (prefs[AppSettingsKeys.keyExpandedDrawerGroups] ?: AppSettings.DEFAULT_EXPANDED_DRAWER_GROUPS)
                .toMutableSet()
            if (!current.add(cleanGroup)) {
                current.remove(cleanGroup)
            }
            prefs[AppSettingsKeys.keyExpandedDrawerGroups] = current
        }
    }

internal suspend fun AppSettingsPreferences.resetNavigationOrderImpl() {
        context.appSettingsDataStore.edit { prefs ->
            prefs.remove(AppSettingsKeys.keyDrawerSectionOrder)
            prefs.remove(AppSettingsKeys.keyDrawerSubItemOrder)
        }
    }

    // ---- Gallery & Storage ----
internal suspend fun AppSettingsPreferences.setViewModeImpl(mode: GalleryViewMode) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyViewMode] = mode.name }
    }

internal suspend fun AppSettingsPreferences.toggleViewModeImpl() {
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyViewMode]
                ?.let { runCatching { GalleryViewMode.valueOf(it) }.getOrNull() }
                ?: GalleryViewMode.FOLDERS
            prefs[AppSettingsKeys.keyViewMode] = if (current == GalleryViewMode.FOLDERS) {
                GalleryViewMode.ALL_MEDIA.name
            } else {
                GalleryViewMode.FOLDERS.name
            }
        }
    }

internal fun AppSettingsPreferences.setSessionShowHiddenFoldersImpl(show: Boolean) {
        _sessionShowHiddenFolders.value = show
    }

internal fun AppSettingsPreferences.resetSessionHiddenFoldersImpl() {
        _sessionShowHiddenFolders.value = false
    }

internal suspend fun AppSettingsPreferences.setShowHiddenFoldersImpl(show: Boolean) {
        _sessionShowHiddenFolders.value = show
        context.appSettingsDataStore.edit { prefs ->
            prefs.remove(AppSettingsKeys.keyShowHidden)
            val policy = HiddenFoldersAutoHidePolicy.fromStored(prefs[AppSettingsKeys.keyHiddenFoldersAutoHidePolicy])
            prefs[AppSettingsKeys.keyPersistedShowHidden] = if (policy == HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY) {
                show
            } else {
                false
            }
        }
    }

internal suspend fun AppSettingsPreferences.setHiddenFoldersAutoHidePolicyImpl(policy: HiddenFoldersAutoHidePolicy) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyHiddenFoldersAutoHidePolicy] = policy.name
            prefs.remove(AppSettingsKeys.keyShowHidden)
            prefs[AppSettingsKeys.keyPersistedShowHidden] = if (policy == HiddenFoldersAutoHidePolicy.NEVER_MANUAL_ONLY) {
                _sessionShowHiddenFolders.value
            } else {
                false
            }
        }
    }

internal suspend fun AppSettingsPreferences.setLanGalleryVisibilityPolicyImpl(policy: LanGalleryVisibilityPolicy) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyLanGalleryVisibilityPolicy] = policy.name
        }
    }

internal suspend fun AppSettingsPreferences.setShowUnlockedLanFoldersImpl(show: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyShowUnlockedLanFolders] = show
        }
    }

internal suspend fun AppSettingsPreferences.setVideoControlsAutoHideSecondsImpl(seconds: Int) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyVideoControlsAutoHideSeconds] = seconds.coerceIn(0, 60)
        }
    }

internal suspend fun AppSettingsPreferences.setOpenedMediaBrightnessModeImpl(mode: OpenedMediaBrightnessMode) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyOpenedMediaBrightnessMode] = mode.name
        }
    }

internal suspend fun AppSettingsPreferences.setOpenedMediaCustomBrightnessPercentImpl(percent: Int) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyOpenedMediaCustomBrightnessPercent] = percent.coerceIn(5, 100)
        }
    }

internal suspend fun AppSettingsPreferences.setRememberedViewerBrightnessPercentImpl(percent: Int) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyRememberedViewerBrightnessPercent] =
                if (percent < 0) -1 else percent.coerceIn(5, 100)
        }
    }

internal suspend fun AppSettingsPreferences.setVideoHorizontalDragSeekEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyVideoHorizontalDragSeekEnabled] = enabled
        }
    }

internal suspend fun AppSettingsPreferences.setAllowVolumeKeyBoostOver100Impl(enabled: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyAllowVolumeKeyBoostOver100] = enabled
        }
    }

internal suspend fun AppSettingsPreferences.setFilterModeImpl(mode: FolderFilterMode) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyFilterMode] = mode.name }
    }

internal suspend fun AppSettingsPreferences.setFolderVisibilityInCurrentModeImpl(bucketId: String, visible: Boolean) {
        context.appSettingsDataStore.edit { prefs ->
            val mode = prefs[AppSettingsKeys.keyFilterMode]
                ?.let { runCatching { FolderFilterMode.valueOf(it) }.getOrNull() }
                ?: FolderFilterMode.EXCLUDE_MODE
            when (mode) {
                FolderFilterMode.EXCLUDE_MODE -> {
                    val current = prefs[AppSettingsKeys.keyExcludedBuckets]?.toMutableSet() ?: mutableSetOf()
                    if (visible) current.remove(bucketId) else current.add(bucketId)
                    prefs[AppSettingsKeys.keyExcludedBuckets] = current
                }
                FolderFilterMode.INCLUDE_ONLY_MODE -> {
                    val current = prefs[AppSettingsKeys.keyIncludedBuckets]?.toMutableSet() ?: mutableSetOf()
                    if (visible) current.add(bucketId) else current.remove(bucketId)
                    prefs[AppSettingsKeys.keyIncludedBuckets] = current
                }
            }
        }
    }

internal suspend fun AppSettingsPreferences.excludeFoldersBatchImpl(bucketIds: Collection<String>) {
        if (bucketIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val mode = prefs[AppSettingsKeys.keyFilterMode]
                ?.let { runCatching { FolderFilterMode.valueOf(it) }.getOrNull() }
                ?: FolderFilterMode.EXCLUDE_MODE
            when (mode) {
                FolderFilterMode.EXCLUDE_MODE -> {
                    val current = prefs[AppSettingsKeys.keyExcludedBuckets]?.toMutableSet() ?: mutableSetOf()
                    current.addAll(bucketIds)
                    prefs[AppSettingsKeys.keyExcludedBuckets] = current
                }
                FolderFilterMode.INCLUDE_ONLY_MODE -> {
                    val current = prefs[AppSettingsKeys.keyIncludedBuckets]?.toMutableSet() ?: mutableSetOf()
                    current.removeAll(bucketIds.toSet())
                    prefs[AppSettingsKeys.keyIncludedBuckets] = current
                }
            }
        }
    }

internal suspend fun AppSettingsPreferences.restoreExcludedFoldersImpl(bucketIds: Collection<String>) {
        if (bucketIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val mode = prefs[AppSettingsKeys.keyFilterMode]
                ?.let { runCatching { FolderFilterMode.valueOf(it) }.getOrNull() }
                ?: FolderFilterMode.EXCLUDE_MODE
            when (mode) {
                FolderFilterMode.EXCLUDE_MODE -> {
                    val current = prefs[AppSettingsKeys.keyExcludedBuckets]?.toMutableSet() ?: mutableSetOf()
                    current.removeAll(bucketIds.toSet())
                    prefs[AppSettingsKeys.keyExcludedBuckets] = current
                }
                FolderFilterMode.INCLUDE_ONLY_MODE -> {
                    val current = prefs[AppSettingsKeys.keyIncludedBuckets]?.toMutableSet() ?: mutableSetOf()
                    current.addAll(bucketIds)
                    prefs[AppSettingsKeys.keyIncludedBuckets] = current
                }
            }
        }
    }

internal suspend fun AppSettingsPreferences.setProtectedFolderImpl(bucketId: String, isProtected: Boolean) {
        setProtectedFoldersBatch(listOf(bucketId), isProtected)
    }

internal suspend fun AppSettingsPreferences.setProtectedFoldersBatchImpl(bucketIds: Collection<String>, isProtected: Boolean) {
        if (bucketIds.isEmpty()) return
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyProtectedBuckets]?.toMutableSet() ?: mutableSetOf()
            if (isProtected) current.addAll(bucketIds) else current.removeAll(bucketIds.toSet())
            prefs[AppSettingsKeys.keyProtectedBuckets] = current
        }
    }

internal suspend fun AppSettingsPreferences.resetFolderFiltersImpl() {
        context.appSettingsDataStore.edit { prefs ->
            prefs[AppSettingsKeys.keyFilterMode] = FolderFilterMode.EXCLUDE_MODE.name
            prefs[AppSettingsKeys.keyExcludedBuckets] = emptySet()
            prefs[AppSettingsKeys.keyIncludedBuckets] = emptySet()
        }
    }

internal suspend fun AppSettingsPreferences.setFolderGridColumnsImpl(columns: Int) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyFolderGridColumns] = GalleryGridSizing.clampFolderColumns(columns)
        }
    }

internal suspend fun AppSettingsPreferences.setMediaGridColumnsImpl(columns: Int) {
        val clamped = GalleryGridSizing.clampMediaColumns(columns)
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyMediaGridColumns] = clamped
            it[AppSettingsKeys.keyGridColumns] = clamped
        }
    }

internal suspend fun AppSettingsPreferences.setGridColumnsImpl(columns: Int) = setMediaGridColumns(columns)

internal suspend fun AppSettingsPreferences.setThumbnailFitModeImpl(mode: ThumbnailFitMode) {
        context.appSettingsDataStore.edit {
            it[AppSettingsKeys.keyThumbnailFitMode] = mode.name
        }
    }

internal suspend fun AppSettingsPreferences.toggleThumbnailFitModeImpl() {
        context.appSettingsDataStore.edit { prefs ->
            val current = prefs[AppSettingsKeys.keyThumbnailFitMode]
                ?.let { runCatching { ThumbnailFitMode.valueOf(it) }.getOrNull() }
                ?: ThumbnailFitMode.SQUARED_CROP
            prefs[AppSettingsKeys.keyThumbnailFitMode] = current.toggled().name
        }
    }

internal suspend fun AppSettingsPreferences.setSortOptionImpl(option: GallerySortOption) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keySortOption] = option.name }
    }

internal suspend fun AppSettingsPreferences.setRecycleBinEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRecycleBinEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setRecycleBinRetentionDaysImpl(days: Int) {
        val valid = when {
            days <= 7 -> 7
            days <= 14 -> 14
            else -> 30
        }
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRecycleBinRetentionDays] = valid }
    }

internal suspend fun AppSettingsPreferences.setRadioHeadsetPauseBehaviorImpl(behavior: RadioHeadsetPauseBehavior) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRadioHeadsetPauseBehavior] = behavior.name }
    }

internal suspend fun AppSettingsPreferences.setRadioHideStationLogosImpl(hide: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyRadioHideStationLogos] = hide }
    }

internal suspend fun AppSettingsPreferences.setAudiobookSleepTimerDefaultPresetImpl(preset: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookSleepTimerDefaultPreset] = preset.trim().ifBlank { "MIN_30" } }
    }

internal suspend fun AppSettingsPreferences.setAudiobookSleepFadeOutEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookSleepFadeOutEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAudiobookSleepChimeEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookSleepChimeEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAudiobookShakeToExtendEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookShakeToExtendEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAudiobookShakeSensitivityImpl(sensitivity: String) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookShakeSensitivity] = sensitivity.trim().ifBlank { "MEDIUM" } }
    }

internal suspend fun AppSettingsPreferences.setAudiobookFaceDownPauseEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookFaceDownPauseEnabled] = enabled }
    }

internal suspend fun AppSettingsPreferences.setAudiobookFaceDownAutoResumeEnabledImpl(enabled: Boolean) {
        context.appSettingsDataStore.edit { it[AppSettingsKeys.keyAudiobookFaceDownAutoResumeEnabled] = enabled }
    }

