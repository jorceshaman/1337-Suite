package com.danielsapps.suite1337.core.gallery

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Environment
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Reactive MediaStore + expanded disk scanner + Android 11+ FUSE `.nomedia` gallery repository.
 *
 * - Observes `MediaStore.Images`, `MediaStore.Video`, `MediaStore.Audio`, and `MediaStore.Files`
 *   via [ContentObserver] and combines with [AppSettingsPreferences] + [PrivacyLockManager].
 * - Validates backing file existence and non-zero length before emitting items or folder covers,
 *   immediately calling [onEvictStaleUri] for deleted/stale files so Coil & FFmpeg caches stay clean.
 * - Indexes all extensions in [MediaFormatRegistry], including formats Android's MediaStore skips
 *   (`.jxl`, `.psd`, `.qoi`, `.mkv`/`.ts`/`.vob`, `.opus`/`.ac3`/`.dts`, keygen trackers, MIDIs).
 * - Detects hidden (`.nomedia`) folders under Android 11+ FUSE.
 * - Classifies each folder's [FolderMediaTag] set via [FolderMediaClassifier] on `Dispatchers.IO`,
 *   honoring user-assigned manual single or multi-tag overrides, pinned folders, custom covers,
 *   and the pinned **Favorites** virtual album.
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class MediaStoreRepository(
    private val context: Context,
    private val preferences: GalleryFilterPreferences,
    private val appSettingsPreferences: AppSettingsPreferences? = null,
    private val folderMediaClassifier: FolderMediaClassifier? = null,
    private val privacyLockManager: PrivacyLockManager? = null,
    private val folderSummaryCache: GalleryFolderSummaryCache? = null,
    private val mediaItemsLoaderOverride: ((Boolean) -> List<GalleryMediaItem>)? = null,
    private val onEvictStaleUri: (Uri, String?) -> Unit = { _, _ -> }
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val safScanner by lazy { SafNomediaScanner(context) }
    private val manualRefreshTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun refresh() {
        manualRefreshTrigger.tryEmit(Unit)
    }

    private val settingsSignal: Flow<AppSettings> =
        appSettingsPreferences?.settingsFlow ?: flowOf(AppSettings())

    private val privacyUnlockedSignal: Flow<Boolean> =
        privacyLockManager?.isUnlocked ?: flowOf(true)

    private val contentObserverTickFlow: Flow<Unit> = callbackFlow {
        val resolver = context.contentResolver
        if (resolver == null) {
            awaitClose { }
            return@callbackFlow
        }
        val mainHandler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                val target = uri?.path ?: uri?.toString()
                if (com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackSelfWriteGuard.shouldSuppressObserverEvent(target)) return
                trySend(Unit)
            }
        }
        runCatching {
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, observer)
        }
        awaitClose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }.conflate().debounce(250L)

    private val mediaStoreChangeSignal: Flow<Long> = run {
        var version = 1L
        merge(contentObserverTickFlow, manualRefreshTrigger)
            .map { ++version }
            .onStart { emit(1L) }
    }.shareIn(
        scope = repoScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        replay = 1
    )

    private data class RawMediaSnapshot(
        val allItems: List<GalleryMediaItem>,
        val includeHiddenFolders: Boolean,
        val isPlaceholder: Boolean = false
    )

    private val includeHiddenAllowedFlow: Flow<Boolean> = combine(
        preferences.preferencesFlow.map { it.showHiddenFolders }.distinctUntilChanged(),
        settingsSignal.map { Triple(it.showHiddenFolders, it.requirePrivacyAuth, it.isHiddenFoldersFeatureEnabled) }.distinctUntilChanged(),
        privacyUnlockedSignal.distinctUntilChanged()
    ) { prefHidden, (settingsHidden, requireAuth, featureEnabled), unlocked ->
        (prefHidden || settingsHidden) && featureEnabled && (!requireAuth || unlocked)
    }.distinctUntilChanged()

    private val sharedRawMediaSnapshotFlow: SharedFlow<RawMediaSnapshot> = combine(
        includeHiddenAllowedFlow,
        mediaStoreChangeSignal
    ) { includeHidden, _ ->
        withContext(Dispatchers.IO) {
            RawMediaSnapshot(
                allItems = collectAllMediaItems(includeHiddenFolders = includeHidden),
                includeHiddenFolders = includeHidden,
                isPlaceholder = false
            )
        }
    }.shareIn(
        scope = repoScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        replay = 1
    )

    /**
     * Unfiltered list of ALL discovered folders (used by Manage Folders Include/Exclude sheet
     * so excluded folders remain visible and toggleable).
     *
     * Uses 2-stage cold-start loading: emits cached album summaries from [folderSummaryCache]
     * immediately on `Dispatchers.IO` before the live `MediaStore` query finishes, then merges
     * unchanged buckets and updates the snapshot atomically.
     */
    fun observeAllDiscoveredFolders(): Flow<List<GalleryFolder>> {
        val decorationSliceFlow = settingsSignal.map {
            DiscoveryDecorationSlice(
                manualTagSets = it.manualFolderTagSets,
                pinnedBucketIds = it.pinnedBucketIds,
                protectedBucketIds = it.protectedBucketIds,
                customCovers = it.customFolderCovers
            )
        }.distinctUntilChanged()

        val cachedStartFlow: Flow<List<GalleryFolder>> = if (folderSummaryCache == null) {
            flowOf()
        } else {
            flow {
                val cached = withContext(Dispatchers.IO) { folderSummaryCache.load() }
                if (cached.isNotEmpty()) emit(cached)
            }
        }

        val liveFoldersFlow: Flow<List<GalleryFolder>> = combine(
            sharedRawMediaSnapshotFlow,
            decorationSliceFlow
        ) { snapshot, config ->
            withContext(Dispatchers.IO) {
                val allItems = snapshot.allItems
                val folders = groupItemsIntoFolders(allItems) { item ->
                    isItemBackingFileValid(item)
                }
                val classified = classifyFolders(
                    folders = folders,
                    allItems = allItems,
                    manualTagOverrides = config.manualTagSets
                )
                val decorated = applyFolderDecorations(
                    folders = classified,
                    allItems = allItems,
                    pinnedBucketIds = config.pinnedBucketIds,
                    protectedBucketIds = config.protectedBucketIds,
                    customCovers = config.customCovers
                )
                if (!snapshot.isPlaceholder && !snapshot.includeHiddenFolders) {
                    folderSummaryCache?.save(decorated)
                }
                decorated
            }
        }

        return flow {
            var previous: List<GalleryFolder> = emptyList()
            var emittedLive = false
            merge(
                cachedStartFlow.map { true to it },
                liveFoldersFlow.map { false to it }
            ).collect { (isCache, folders) ->
                if (isCache && emittedLive) return@collect
                if (!isCache) emittedLive = true
                val merged = if (isCache) folders else GalleryFolderSummaryCache.mergeUnchangedBuckets(previous, folders)
                previous = merged
                emit(merged)
            }
        }
    }

    /**
     * Visible folders after applying `showHiddenFolders`, biometric privacy lock,
     * Include/Exclude filter rules, optional [FolderMediaTag] filter bar, pinned ordering,
     * and the pinned **Favorites** virtual album when favorites exist.
     */
    fun observeFolders(
        searchQuery: String = "",
        sortOption: GallerySortOption? = null,
        mediaTypeFilter: FolderMediaTag? = null
    ): Flow<List<GalleryFolder>> {
        return observeFolderRollup(searchQuery, sortOption, mediaTypeFilter).map { it.topLevel }.distinctUntilChanged()
    }

    /**
     * Immediate child folder cards of a collapsed parent card (System Tones, user group, or
     * nested tree). Empty when [parentBucketId] is not a parent under the current rollup settings.
     */
    fun observeChildFolders(parentBucketId: String): Flow<List<GalleryFolder>> =
        observeFolderRollup().map { it.childrenByParent[parentBucketId].orEmpty() }

    /**
     * Folders (including `.nomedia`-hidden / unindexed disk folders when unlocked) after
     * filtering, sorting and the parent-folder rollup toggles; [FolderRollupResult.topLevel] is
     * what Folders View shows while the remaining cards are revealed only inside their parent.
     */
    fun observeFolderRollup(
        searchQuery: String = "",
        sortOption: GallerySortOption? = null,
        mediaTypeFilter: FolderMediaTag? = null
    ): Flow<FolderRollupResult> {
        return combine(
            observeAllDiscoveredFolders(),
            sharedRawMediaSnapshotFlow.onStart { emit(RawMediaSnapshot(emptyList(), false, isPlaceholder = true)) },
            preferences.preferencesFlow,
            settingsSignal,
            privacyUnlockedSignal
        ) { allFolders, snapshot, prefs, settings, unlocked ->
            val hiddenPermitted = prefs.showHiddenFolders && (!settings.requirePrivacyAuth || unlocked)
            val effectivePrefs = prefs.copy(showHiddenFolders = hiddenPermitted)

            val favoritesFolder = if (!snapshot.isPlaceholder && settings.favoriteUris.isNotEmpty()) {
                withContext(Dispatchers.Default) {
                    buildFavoritesVirtualFolderFromItems(
                        allItems = snapshot.allItems,
                        favoriteUris = settings.favoriteUris,
                        effectivePrefs = effectivePrefs
                    )
                }
            } else {
                null
            }

            val effectiveTagFilter = mediaTypeFilter ?: prefs.folderMediaTypeFilter
            val combinedFolders = buildList {
                if (favoritesFolder != null) add(favoritesFolder)
                addAll(allFolders)
            }
            val effectiveSort = sortOption ?: prefs.sortOption
            val flat = filterAndSortFolders(
                folders = combinedFolders,
                prefs = effectivePrefs,
                searchQuery = searchQuery,
                sortOption = effectiveSort,
                mediaTypeFilter = effectiveTagFilter,
                tagSearchLabel = { safeString(it.labelRes, it.name.replace('_', ' ')) }
            )
            // Active searches always show flat matches so nothing is hidden inside a parent card.
            if (searchQuery.isNotBlank()) {
                FolderRollupResult(flat, emptyMap(), emptyMap())
            } else {
                withContext(Dispatchers.Default) {
                    val baseRolled = FolderRollup.apply(
                        folders = flat,
                        options = FolderRollupOptions(
                            collapseSystemAudio = settings.collapseSystemAudioFolders,
                            collapseNestedTrees = false,
                            userGroups = FolderRollup.parseUserGroups(settings.userFolderGroups)
                        ),
                        systemTonesLabel = safeString(R.string.folder_rollup_ringtones_notifications, "Ringtones & Notifications"),
                        systemTonesPath = safeString(R.string.folder_rollup_system_tones_path, "System Audio/"),
                        userGroupPath = safeString(R.string.folder_rollup_user_group_path, "Group/")
                    )
                    GallerySubfolderGroupingEngine.applyLocalRollupWithDepth(
                        baseRollup = baseRolled,
                        collapseNestedSubfolders = settings.collapseNestedFolderTrees,
                        maxDepth = settings.subfolderGroupingMaxDepth
                    ).let { rolled ->
                        rolled.copy(
                            topLevel = sortFolders(rolled.topLevel, effectiveSort),
                            childrenByParent = rolled.childrenByParent.mapValues { (_, kids) ->
                                sortFolders(kids, effectiveSort)
                            }
                        )
                    }
                }
            }
        }
    }
    /**
     * Returns strictly the media items inside [bucketId] (or all favorited items if [bucketId]
     * is [FAVORITES_BUCKET_ID]).
     */
    fun observeMediaInFolder(
        bucketId: String,
        filter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        searchQuery: String = "",
        sortOption: GallerySortOption? = null
    ): Flow<List<GalleryMediaItem>> {
        if (com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge.isSessionScope(bucketId)) {
            return kotlinx.coroutines.flow.flow {
                val items = com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
                    .getSession(bucketId)?.lazyMediaItems.orEmpty()
                if (filter == GalleryMediaFilter.ALL && searchQuery.isBlank() && sortOption == null) {
                    emit(items)
                } else {
                    emit(filterAndSortItems(items, filter, searchQuery, sortOption ?: GallerySortOption.NAME_ASC))
                }
            }
        }
        val isFavoritesBucket = bucketId == FAVORITES_BUCKET_ID
        val isHiddenBucket = bucketId.startsWith(HIDDEN_BUCKET_PREFIX)
        val isDiskBucket = bucketId.startsWith(DISK_BUCKET_PREFIX)
        val isVirtualRollup = FolderRollup.isRollupId(bucketId)
        return combine(
            mediaStoreChangeSignal,
            preferences.preferencesFlow,
            settingsSignal,
            privacyUnlockedSignal
        ) { _, prefs, settings, unlocked ->
            val hiddenPermitted = prefs.showHiddenFolders && (!settings.requirePrivacyAuth || unlocked)
            val effectivePrefs = prefs.copy(showHiddenFolders = hiddenPermitted)
            val raw = withContext(Dispatchers.IO) {
                when {
                    isVirtualRollup -> emptyList()
                    isFavoritesBucket -> {
                        val favSet = settings.favoriteUris
                        if (favSet.isEmpty()) {
                            emptyList()
                        } else {
                            collectAllMediaItems(includeHiddenFolders = hiddenPermitted)
                                .filter { item ->
                                    item.uri.toString() in favSet &&
                                        effectivePrefs.isFolderVisible(item.bucketId, item.isHiddenFile) &&
                                        isItemBackingFileValid(item)
                                }
                        }
                    }
                    isHiddenBucket -> {
                        if (!hiddenPermitted) {
                            emptyList()
                        } else if (SafBucketId.decode(bucketId) != null) {
                            safScanner.listHiddenDirectory(bucketId)
                        } else {
                            scanSingleDirectory(
                                folderAbsolutePath = bucketId.removePrefix(HIDDEN_BUCKET_PREFIX),
                                asHidden = true
                            )
                        }
                    }
                    isDiskBucket -> {
                        scanSingleDirectory(
                            folderAbsolutePath = bucketId.removePrefix(DISK_BUCKET_PREFIX),
                            asHidden = false
                        )
                    }
                    else -> {
                        val msItems = queryMediaStoreImages(bucketIdFilter = bucketId) +
                            queryMediaStoreVideos(bucketIdFilter = bucketId) +
                            queryMediaStoreAudio(bucketIdFilter = bucketId)
                        val diskSupplements = scanSupplementsForRegularBucket(bucketId, msItems)
                        (msItems + diskSupplements).distinctBy { it.uri.toString() }.distinctBy { it.id }
                    }
                }
            }
            filterAndSortItems(
                items = raw,
                filter = filter,
                searchQuery = searchQuery,
                sortOption = sortOption ?: prefs.sortOption
            )
        }
    }

    /**
     * Chronological timeline across all visible (non-excluded) folders for All Media view.
     */
    fun observeAllMedia(
        filter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        searchQuery: String = "",
        sortOption: GallerySortOption? = null
    ): Flow<List<GalleryMediaItem>> {
        return combine(
            sharedRawMediaSnapshotFlow,
            preferences.preferencesFlow,
            settingsSignal,
            privacyUnlockedSignal
        ) { snapshot, prefs, settings, unlocked ->
            val hiddenPermitted = prefs.showHiddenFolders && (!settings.requirePrivacyAuth || unlocked)
            val effectivePrefs = prefs.copy(showHiddenFolders = hiddenPermitted)
            val raw = withContext(Dispatchers.Default) {
                snapshot.allItems.filter { item ->
                    effectivePrefs.isFolderVisible(item.bucketId, item.isHiddenFile)
                }
            }
            filterAndSortItems(
                items = raw,
                filter = filter,
                searchQuery = searchQuery,
                sortOption = sortOption ?: prefs.sortOption
            )
        }
    }

    /**
     * One-shot IO snapshot of all visible media items (used by SearchScreen and PlacesScreen).
     */
    suspend fun loadAllVisibleMediaSnapshot(): List<GalleryMediaItem> = withContext(Dispatchers.IO) {
        val settings = appSettingsPreferences?.awaitLoadedSettings() ?: AppSettings()
        val prefs = runCatching { preferences.preferencesFlow.first() }.getOrDefault(GalleryPreferencesState())
        val unlocked = privacyLockManager?.isUnlocked?.value ?: true
        val hiddenPermitted = (prefs.showHiddenFolders && settings.showHiddenFolders) &&
            settings.isHiddenFoldersFeatureEnabled &&
            (!settings.requirePrivacyAuth || unlocked)
        val effectivePrefs = prefs.copy(showHiddenFolders = hiddenPermitted)
        collectAllMediaItems(includeHiddenFolders = hiddenPermitted)
            .filter { item ->
                effectivePrefs.isFolderVisible(item.bucketId, item.isHiddenFile) &&
                    isItemBackingFileValid(item)
            }
            .distinctBy { it.uri.toString() }
            .distinctBy { it.id }
    }

    /**
     * Enumerates device photos matching [MediaFormatRegistry.IMAGE_EXTENSIONS] (standard, animated,
     * vector, exotic, and all 20 Camera RAW formats) in bounded [pageSize] chunks without loading
     * video or audio cursors.
     *
     * Hidden (`.nomedia`) and `"hidden:..."` folders are strictly gated behind
     * [includeHiddenFolders], feature visibility, and [PrivacyLockManager] unlock state.
     */
    suspend fun enumerateLibraryPhotosPaged(
        includeHiddenFolders: Boolean,
        targetBucketIds: Set<String>? = null,
        pageSize: Int = 250,
        onPage: suspend (List<GalleryMediaItem>) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val settings = appSettingsPreferences?.awaitLoadedSettings() ?: AppSettings()
        val prefs = runCatching { preferences.preferencesFlow.first() }.getOrDefault(GalleryPreferencesState())
        val unlocked = privacyLockManager?.isUnlocked?.value ?: true
        val hiddenPermitted = includeHiddenFolders &&
            settings.isHiddenFoldersFeatureEnabled &&
            (!settings.requirePrivacyAuth || unlocked)
        val effectivePrefs = prefs.copy(showHiddenFolders = hiddenPermitted)
        val safePageSize = pageSize.coerceIn(25, 500)
        val bucketFilterSet = targetBucketIds?.takeIf { it.isNotEmpty() }

        val msImages = queryMediaStoreImages()
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        val rootPath = root?.absolutePath?.trimEnd(File.separatorChar).orEmpty()

        val indexedPathsLower = HashSet<String>(msImages.size * 2)
        val bucketByRelDir = HashMap<String, Pair<String, String>>()
        msImages.forEach { item ->
            val relNorm = normalizeRelDir(item.relativePath)
            if (relNorm.isNotEmpty() && !bucketByRelDir.containsKey(relNorm)) {
                bucketByRelDir[relNorm] = item.bucketId to item.bucketName
            }
            if (rootPath.isNotEmpty()) {
                indexedPathsLower += buildAbsolutePath(rootPath, item.relativePath, item.displayName)
                    .lowercase(Locale.US)
            }
        }

        val pageBuffer = ArrayList<GalleryMediaItem>(safePageSize)
        val seenUris = HashSet<String>(msImages.size)
        var totalEmitted = 0

        suspend fun emitCandidate(item: GalleryMediaItem) {
            if (!item.isImage || item.isVideo || item.isAudio) return
            if (item.extension.isNotBlank() && item.extension.lowercase(Locale.US) !in MediaFormatRegistry.IMAGE_EXTENSIONS) {
                return
            }
            if (item.isHiddenFile && !hiddenPermitted) return
            if (bucketFilterSet != null) {
                if (item.bucketId !in bucketFilterSet) return
            } else if (!effectivePrefs.isFolderVisible(item.bucketId, item.isHiddenFile)) {
                return
            }
            if (!isItemBackingFileValid(item)) return
            val key = item.uri.toString()
            if (!seenUris.add(key)) return
            pageBuffer += item
            totalEmitted++
            if (pageBuffer.size >= safePageSize) {
                val batch = pageBuffer.toList()
                pageBuffer.clear()
                onPage(batch)
            }
        }

        for (item in msImages) {
            emitCandidate(item)
        }

        if (hiddenPermitted) {
            val thumbRootExclusions = MediaStoreScanHelpers.buildThumbRootExcludePrefixes(appSettingsPreferences)
            val diskItems = MediaStoreScanHelpers.scanStorageForUnindexedAndHidden(
                context = context,
                root = root,
                indexedPathsLower = indexedPathsLower,
                bucketByRelDir = bucketByRelDir,
                includeHiddenFolders = true,
                thumbRootExcludePrefixes = thumbRootExclusions
            )
            for (item in diskItems) {
                if (item.isImage) emitCandidate(item)
            }
            for (item in MediaStoreScanHelpers.safHiddenItems(appSettingsPreferences, safScanner, includeHiddenFolders = true)) {
                if (item.isImage) emitCandidate(item)
            }
        }

        if (pageBuffer.isNotEmpty()) {
            onPage(pageBuffer.toList())
            pageBuffer.clear()
        }
        totalEmitted
    }

    private fun safeString(@androidx.annotation.StringRes resId: Int, fallback: String): String =
        runCatching { context.getString(resId) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: fallback

    private fun buildFavoritesVirtualFolderFromItems(
        allItems: List<GalleryMediaItem>,
        favoriteUris: Set<String>,
        effectivePrefs: GalleryPreferencesState
    ): GalleryFolder? {
        val favItems = allItems.filter { item ->
            item.uri.toString() in favoriteUris &&
                effectivePrefs.isFolderVisible(item.bucketId, item.isHiddenFile) &&
                isItemBackingFileValid(item)
        }
        if (favItems.isEmpty()) return null
        val sorted = favItems.sortedWith(GallerySortComparators.mediaComparator(GallerySortOption.DATE_DESC))
        val cover = sorted.firstOrNull { !it.isAudio } ?: sorted.first()
        val latestModMs = GallerySortComparators.effectiveDateModifiedMs(sorted.first())
        val totalSize = favItems.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val classification = FolderMediaClassifier.classifyItems(favItems)
        return GalleryFolder(
            bucketId = FAVORITES_BUCKET_ID,
            displayName = safeString(R.string.gallery_favorites_album_name, "Favorites"),
            relativePath = safeString(R.string.gallery_virtual_album_path, "Virtual/"),
            coverUri = cover.uri,
            coverIsVideo = cover.isVideo,
            itemCount = favItems.size,
            latestModifiedSec = latestModMs / 1_000L,
            isHiddenFolder = false,
            mediaTag = classification.tag,
            isManualTag = false,
            mediaTags = classification.tags,
            isPinned = true,
            isProtected = false,
            isVirtualFavorites = true,
            hasCustomCover = false,
            totalSizeBytes = totalSize,
            latestModifiedMs = latestModMs
        )
    }

    private suspend fun classifyFolders(
        folders: List<GalleryFolder>,
        allItems: List<GalleryMediaItem>,
        manualTagOverrides: Map<String, Set<FolderMediaTag>>
    ): List<GalleryFolder> {
        val byBucket = allItems.groupBy { it.bucketId }
        val classifier = folderMediaClassifier
        return folders.map { folder ->
            val manualSet = manualTagOverrides[folder.bucketId]?.takeIf { it.isNotEmpty() }
            if (manualSet != null) {
                folder.copy(
                    mediaTag = FolderMediaClassifier.resolvePrimaryTag(manualSet),
                    isManualTag = true,
                    mediaTags = manualSet
                )
            } else {
                val bucketItems = byBucket[folder.bucketId].orEmpty()
                val classification = if (classifier != null) {
                    classifier.classifyFolderWithTagSets(
                        bucketId = folder.bucketId,
                        items = bucketItems,
                        manualTagOverrides = manualTagOverrides
                    )
                } else {
                    FolderMediaClassifier.classifyItems(bucketItems)
                }
                folder.copy(
                    mediaTag = classification.tag,
                    isManualTag = classification.isManualOverride,
                    mediaTags = classification.tags
                )
            }
        }
    }

    private fun applyFolderDecorations(
        folders: List<GalleryFolder>,
        allItems: List<GalleryMediaItem>,
        pinnedBucketIds: Set<String>,
        protectedBucketIds: Set<String>,
        customCovers: Map<String, String>
    ): List<GalleryFolder> {
        val itemsByUriString = allItems.associateBy { it.uri.toString() }
        return folders.map { folder ->
            val customUriStr = customCovers[folder.bucketId]
            val customItem = customUriStr?.let { itemsByUriString[it] }
            val resolvedCover = if (customItem != null && isItemBackingFileValid(customItem)) {
                Triple(customItem.uri, customItem.isVideo, true)
            } else if (!customUriStr.isNullOrBlank()) {
                val parsed = runCatching { Uri.parse(customUriStr) }.getOrNull()
                if (parsed != null && isUriReadable(parsed)) {
                    Triple(parsed, false, true)
                } else {
                    if (parsed != null) onEvictStaleUri(parsed, parsed.path)
                    Triple(folder.coverUri, folder.coverIsVideo, false)
                }
            } else {
                Triple(folder.coverUri, folder.coverIsVideo, false)
            }

            folder.copy(
                coverUri = resolvedCover.first,
                coverIsVideo = resolvedCover.second,
                hasCustomCover = resolvedCover.third,
                isPinned = folder.bucketId in pinnedBucketIds,
                isProtected = folder.bucketId in protectedBucketIds
            )
        }
    }

    private fun isUriReadable(uri: Uri): Boolean {
        return try {
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val file = File(uri.path!!)
                file.exists() && file.length() > 0L
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length != 0L
                } ?: false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun collectAllMediaItems(includeHiddenFolders: Boolean): List<GalleryMediaItem> =
        mediaItemsLoaderOverride?.invoke(includeHiddenFolders)
            ?: MediaStoreScanHelpers.collectAllMediaItems(context, appSettingsPreferences, safScanner, includeHiddenFolders, onEvictStaleUri)

    private fun scanSingleDirectory(folderAbsolutePath: String, asHidden: Boolean): List<GalleryMediaItem> =
        MediaStoreScanHelpers.scanSingleDirectory(context, folderAbsolutePath, asHidden)

    private fun fileToMediaItem(
        file: File, bucketId: String, bucketName: String, relativePath: String, isHidden: Boolean
    ): GalleryMediaItem? = MediaStoreScanHelpers.fileToMediaItem(file, bucketId, bucketName, relativePath, isHidden)

    private fun scanSupplementsForRegularBucket(
        bucketId: String,
        msItems: List<GalleryMediaItem>
    ): List<GalleryMediaItem> {
        val sample = msItems.firstOrNull() ?: return emptyList()
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return emptyList()
        val relNorm = sample.relativePath.replace('\\', '/').trim('/').lowercase(Locale.US)
        if (relNorm.isEmpty()) return emptyList()
        val dir = File(root, relNorm)
        if (!dir.exists() || !dir.isDirectory || !dir.canRead()) return emptyList()
        val indexedNamesLower = msItems.mapTo(HashSet()) { it.displayName.lowercase(Locale.US) }
        return dir.listFiles()?.mapNotNull { child ->
            if (!child.isFile || child.name.startsWith(".") || child.length() <= 0L) return@mapNotNull null
            if (child.name.lowercase(Locale.US) in indexedNamesLower) return@mapNotNull null
            fileToMediaItem(child, bucketId, sample.bucketName, sample.relativePath, isHidden = false)
        }.orEmpty()
    }

    private fun queryMediaStoreImages(bucketIdFilter: String? = null): List<GalleryMediaItem> =
        MediaStoreQueryAndSortHelpers.queryMediaStoreImages(context, bucketIdFilter, onEvictStaleUri)

    private fun queryMediaStoreVideos(bucketIdFilter: String? = null): List<GalleryMediaItem> =
        MediaStoreQueryAndSortHelpers.queryMediaStoreVideos(context, bucketIdFilter, onEvictStaleUri)

    private fun queryMediaStoreAudio(bucketIdFilter: String? = null): List<GalleryMediaItem> =
        MediaStoreQueryAndSortHelpers.queryMediaStoreAudio(context, bucketIdFilter, onEvictStaleUri)

    private fun isItemBackingFileValid(item: GalleryMediaItem): Boolean {
        if (item.sizeBytes <= 0L) return false
        if (item.uri.scheme == "file" && !item.uri.path.isNullOrBlank()) {
            val file = File(item.uri.path!!)
            if (!file.exists() || file.length() <= 0L) {
                onEvictStaleUri(item.uri, file.absolutePath)
                return false
            }
        }
        return true
    }

    private data class DiscoveryDecorationSlice(
        val manualTagSets: Map<String, Set<FolderMediaTag>>,
        val pinnedBucketIds: Set<String>,
        val protectedBucketIds: Set<String>,
        val customCovers: Map<String, String>
    )

    companion object {
        const val HIDDEN_BUCKET_PREFIX = "hidden:"
        const val DISK_BUCKET_PREFIX = "disk:"
        const val FAVORITES_BUCKET_ID = "__VIRTUAL_FAVORITES__"

        internal fun isSkippedSystemDirectory(relLower: String): Boolean {
            return relLower == "android/data" ||
                relLower == "android/obb" ||
                relLower == "android/media" ||
                relLower.startsWith("android/data/") ||
                relLower.startsWith("android/obb/") ||
                relLower.startsWith(".trash") ||
                relLower == "lost.dir"
        }

        private fun normalizeRelDir(relativePath: String): String {
            return relativePath
                .replace('\\', '/')
                .trim('/')
                .lowercase(Locale.US)
        }

        private fun buildAbsolutePath(rootPath: String, relativePath: String, displayName: String): String {
            val cleanRel = relativePath.replace('\\', '/').trim('/')
            return if (cleanRel.isEmpty()) {
                "$rootPath/$displayName"
            } else {
                "$rootPath/$cleanRel/$displayName"
            }
        }

        internal fun groupItemsIntoFolders(
            items: List<GalleryMediaItem>,
            isItemValid: (GalleryMediaItem) -> Boolean = { it.sizeBytes > 0L }
        ): List<GalleryFolder> = MediaStoreQueryAndSortHelpers.groupItemsIntoFolders(items, isItemValid)

        internal fun filterAndSortFolders(
            folders: List<GalleryFolder>,
            prefs: GalleryPreferencesState,
            searchQuery: String,
            sortOption: GallerySortOption,
            mediaTypeFilter: FolderMediaTag? = null,
            tagSearchLabel: (FolderMediaTag) -> String = { it.name.replace('_', ' ') }
        ): List<GalleryFolder> = MediaStoreQueryAndSortHelpers.filterAndSortFolders(
            folders, prefs, searchQuery, sortOption, mediaTypeFilter, tagSearchLabel
        )

        internal fun sortFolders(
            filtered: List<GalleryFolder>,
            sortOption: GallerySortOption
        ): List<GalleryFolder> = MediaStoreQueryAndSortHelpers.sortFolders(filtered, sortOption)

        internal fun filterAndSortItems(
            items: List<GalleryMediaItem>,
            filter: GalleryMediaFilter,
            searchQuery: String,
            sortOption: GallerySortOption
        ): List<GalleryMediaItem> = MediaStoreQueryAndSortHelpers.filterAndSortItems(
            items, filter, searchQuery, sortOption
        )
    }
}
