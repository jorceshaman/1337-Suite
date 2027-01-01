package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class GalleryPreferencesState(
    val galleryViewMode: GalleryViewMode = GalleryViewMode.FOLDERS,
    val showHiddenFolders: Boolean = false,
    val lanGalleryVisibilityPolicy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy =
        com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.PER_FOLDER_SETTING,
    val showUnlockedLanFolders: Boolean = true,
    val filterMode: FolderFilterMode = FolderFilterMode.EXCLUDE_MODE,
    val excludedBucketIds: Set<String> = emptySet(),
    val includedBucketIds: Set<String> = emptySet(),
    val protectedBucketIds: Set<String> = emptySet(),
    val pinnedBucketIds: Set<String> = emptySet(),
    val favoriteUris: Set<String> = emptySet(),
    val customFolderCovers: Map<String, String> = emptyMap(),
    val folderMediaTypeFilter: FolderMediaTag? = null,
    val groupFoldersByMediaType: Boolean = false,
    val collapseSystemAudioFolders: Boolean = true,
    val collapseNestedFolderTrees: Boolean = false,
    val subfolderGroupingMaxDepth: Int = com.danielsapps.suite1337.core.settings.AppSettings.DEFAULT_SUBFOLDER_GROUPING_MAX_DEPTH,
    val folderDetailSubfolderLayout: FolderDetailSubfolderLayout = FolderDetailSubfolderLayout.TOP_GRID_TILES,
    val userFolderGroups: List<UserFolderGroup> = emptyList(),
    val nomediaSafTreeUris: Set<String> = emptySet(),
    val manualFolderTagSets: Map<String, Set<FolderMediaTag>> = emptyMap(),
    val folderGridColumns: Int = GalleryGridSizing.DEFAULT_FOLDER_GRID_COLUMNS,
    val mediaGridColumns: Int = GalleryGridSizing.DEFAULT_MEDIA_GRID_COLUMNS,
    val gridColumns: Int = mediaGridColumns,
    val thumbnailFitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP,
    val sortOption: GallerySortOption = GallerySortOption.DATE_DESC
) {
    fun isFolderVisible(bucketId: String, isHiddenFolder: Boolean): Boolean {
        if (bucketId == MediaStoreRepository.FAVORITES_BUCKET_ID) return true
        if (isHiddenFolder && !showHiddenFolders) return false
        return when (filterMode) {
            FolderFilterMode.EXCLUDE_MODE -> bucketId !in excludedBucketIds
            FolderFilterMode.INCLUDE_ONLY_MODE -> {
                if (includedBucketIds.isEmpty()) true else bucketId in includedBucketIds
            }
        }
    }
}

/**
 * Thin projection over [AppSettingsPreferences] so Gallery screens & [MediaStoreRepository]
 * read and write the single consolidated DataStore source of truth with zero duplication.
 */
class GalleryFilterPreferences(private val appSettings: AppSettingsPreferences) {

    val preferencesFlow: Flow<GalleryPreferencesState> = appSettings.settingsFlow.map { s ->
        GalleryPreferencesState(
            galleryViewMode = s.galleryViewMode,
            showHiddenFolders = s.showHiddenFolders && s.isHiddenFoldersFeatureEnabled,
            lanGalleryVisibilityPolicy = s.lanGalleryVisibilityPolicy,
            showUnlockedLanFolders = s.showUnlockedLanFolders,
            filterMode = s.filterMode,
            excludedBucketIds = s.excludedBucketIds,
            includedBucketIds = s.includedBucketIds,
            protectedBucketIds = s.protectedBucketIds,
            pinnedBucketIds = s.pinnedBucketIds,
            favoriteUris = s.favoriteUris,
            customFolderCovers = s.customFolderCovers,
            folderMediaTypeFilter = s.folderMediaTypeFilter,
            groupFoldersByMediaType = s.groupFoldersByMediaType,
            collapseSystemAudioFolders = s.collapseSystemAudioFolders,
            collapseNestedFolderTrees = s.collapseNestedFolderTrees,
            subfolderGroupingMaxDepth = s.subfolderGroupingMaxDepth,
            folderDetailSubfolderLayout = s.folderDetailSubfolderLayout,
            userFolderGroups = FolderRollup.parseUserGroups(s.userFolderGroups),
            nomediaSafTreeUris = s.nomediaSafTreeUris,
            manualFolderTagSets = s.manualFolderTagSets,
            folderGridColumns = s.folderGridColumns,
            mediaGridColumns = s.mediaGridColumns,
            gridColumns = s.mediaGridColumns,
            thumbnailFitMode = s.thumbnailFitMode,
            sortOption = s.sortOption
        )
    }

    suspend fun setViewMode(mode: GalleryViewMode) = appSettings.setViewMode(mode)
    suspend fun toggleViewMode() = appSettings.toggleViewMode()
    suspend fun setShowHiddenFolders(show: Boolean) = appSettings.setShowHiddenFolders(show)
    suspend fun setLanGalleryVisibilityPolicy(
        policy: com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
    ) = appSettings.setLanGalleryVisibilityPolicy(policy)
    suspend fun setShowUnlockedLanFolders(show: Boolean) = appSettings.setShowUnlockedLanFolders(show)
    suspend fun setFilterMode(mode: FolderFilterMode) = appSettings.setFilterMode(mode)
    suspend fun setFolderVisibilityInCurrentMode(bucketId: String, visible: Boolean) =
        appSettings.setFolderVisibilityInCurrentMode(bucketId, visible)
    suspend fun excludeFoldersBatch(bucketIds: Collection<String>) =
        appSettings.excludeFoldersBatch(bucketIds)
    suspend fun restoreExcludedFolders(bucketIds: Collection<String>) =
        appSettings.restoreExcludedFolders(bucketIds)
    suspend fun setProtectedFoldersBatch(bucketIds: Collection<String>, isProtected: Boolean) =
        appSettings.setProtectedFoldersBatch(bucketIds, isProtected)
    suspend fun togglePinnedFolder(bucketId: String) = appSettings.togglePinnedFolder(bucketId)
    suspend fun setPinnedFolders(bucketIds: Collection<String>, pinned: Boolean) =
        appSettings.setPinnedFolders(bucketIds, pinned)
    suspend fun toggleFavoriteUri(uriString: String) = appSettings.toggleFavoriteUri(uriString)
    suspend fun setFavoriteUris(uriStrings: Collection<String>, favorite: Boolean) =
        appSettings.setFavoriteUris(uriStrings, favorite)
    suspend fun setCustomFolderCover(bucketId: String, coverUriString: String?) =
        appSettings.setCustomFolderCover(bucketId, coverUriString)
    suspend fun setFolderMediaTypeFilter(tag: FolderMediaTag?) =
        appSettings.setFolderMediaTypeFilter(tag)
    suspend fun setGroupFoldersByMediaType(grouped: Boolean) =
        appSettings.setGroupFoldersByMediaType(grouped)
    suspend fun setCollapseSystemAudioFolders(collapse: Boolean) =
        appSettings.setCollapseSystemAudioFolders(collapse)
    suspend fun setCollapseNestedFolderTrees(collapse: Boolean) =
        appSettings.setCollapseNestedFolderTrees(collapse)
    suspend fun setSubfolderGroupingMaxDepth(depth: Int) =
        appSettings.setSubfolderGroupingMaxDepth(depth)
    suspend fun setFolderDetailSubfolderLayout(layout: FolderDetailSubfolderLayout) =
        appSettings.setFolderDetailSubfolderLayout(layout)
    suspend fun setOpenedMediaBrightnessMode(mode: com.danielsapps.suite1337.core.settings.OpenedMediaBrightnessMode) =
        appSettings.setOpenedMediaBrightnessMode(mode)
    suspend fun groupFoldersUnderParent(name: String, bucketIds: Collection<String>) =
        appSettings.groupFoldersUnderParent(name, bucketIds)
    suspend fun ungroupFolders(name: String) = appSettings.ungroupFolders(name)
    suspend fun addNomediaSafTree(treeUri: String) = appSettings.addNomediaSafTree(treeUri)
    suspend fun setManualFolderTags(bucketId: String, tags: Set<FolderMediaTag>) =
        appSettings.setManualFolderTags(bucketId, tags)
    suspend fun setManualFolderTagsBatch(bucketIds: Collection<String>, tags: Set<FolderMediaTag>) =
        appSettings.setManualFolderTagsBatch(bucketIds, tags)
    suspend fun resetFolderFilters() = appSettings.resetFolderFilters()
    suspend fun setFolderGridColumns(columns: Int) = appSettings.setFolderGridColumns(columns)
    suspend fun setMediaGridColumns(columns: Int) = appSettings.setMediaGridColumns(columns)
    suspend fun setGridColumns(columns: Int) = appSettings.setGridColumns(columns)
    suspend fun setThumbnailFitMode(mode: ThumbnailFitMode) = appSettings.setThumbnailFitMode(mode)
    suspend fun toggleThumbnailFitMode() = appSettings.toggleThumbnailFitMode()
    suspend fun setSortOption(option: GallerySortOption) = appSettings.setSortOption(option)
}
