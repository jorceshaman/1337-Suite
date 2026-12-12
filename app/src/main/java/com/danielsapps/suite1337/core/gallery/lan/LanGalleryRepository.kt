package com.danielsapps.suite1337.core.gallery.lan

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryMappers.toGalleryFolder
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coordinates user-included network folders for Gallery:
 * - Room persistence (`IncludedNetworkGalleryFolderDao`),
 * - Zero-trace visibility evaluation (`showHiddenFolders` + `PrivacyLockManager` + `LanGalleryVisibilityPolicy`),
 * - `< 100 ms` cold-start unlocked snapshot cache (`filesDir/lan_gallery_albums_snapshot.json`),
 * - Asynchronous `Dispatchers.IO` subfolder discovery & offline/unreachable fallback,
 * - Isolated `ExplorerThumbnailRequest` generation for `explorerThumbnailImageLoader` (`thumbs.1337db`),
 * - Compact `ExplorerEntry` album listings and `ExplorerMediaGalleryBridge` viewer sessions.
 */
class LanGalleryRepository(
    private val dao: IncludedNetworkGalleryFolderDao,
    private val snapshotCache: LanGallerySnapshotCache,
    private val settingsFlow: Flow<AppSettings>,
    private val privacyUnlockedFlow: Flow<Boolean>,
    private val isLocalNetworkPermissionGranted: () -> Boolean,
    private val resolveFileSystemAndMount: suspend (mountId: String) -> Pair<ExplorerMount?, ExplorerFileSystem?>,
    private val isMountCurrentlyReachable: (mount: ExplorerMount?) -> Boolean = { it != null },
    private val enqueueThumbnailsJob: ((mountId: String, providerType: ExplorerProviderType, remotePath: String, displayLabel: String, serverLabel: String) -> Unit)? = null,
    private val uriParser: (String) -> Uri = Uri::parse,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val refreshMutex = Mutex()

    @Volatile
    private var latestSettings: AppSettings = AppSettings()

    @Volatile
    private var latestPrivacyUnlocked: Boolean = false

    @Volatile
    private var latestRegistrations: List<IncludedNetworkGalleryFolderEntity> = emptyList()

    private val _liveAlbumsByFolderId = MutableStateFlow<Map<String, List<LanGalleryAlbumSummary>>>(emptyMap())
    private val _offlineFolderIds = MutableStateFlow<Set<String>>(emptySet())
    private val _albumRefreshNonce = MutableStateFlow(0L)

    // Bounded LRU holding raw ExplorerNode lists strictly for currently permitted LAN albums.
    private val albumNodesCache: MutableMap<String, List<ExplorerNode>> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, List<ExplorerNode>>(16, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ExplorerNode>>?): Boolean =
                    size > MAX_CACHED_ALBUM_LISTINGS
            }
        )

    private val _cachedVisibleMediaItems = MutableStateFlow<Map<String, List<GalleryMediaItem>>>(emptyMap())

    init {
        val unlockedBootSnapshot = snapshotCache.readUnlockedSnapshot()
        if (unlockedBootSnapshot.isNotEmpty()) {
            _liveAlbumsByFolderId.value = unlockedBootSnapshot.groupBy { it.registrationFolderId }
        }
        scope.launch(ioDispatcher) {
            combine(
                dao.observeAll(),
                settingsFlow,
                privacyUnlockedFlow
            ) { regs, settings, privacyUnlocked ->
                Triple(regs, settings, privacyUnlocked)
            }.collect { (regs, settings, privacyUnlocked) ->
                latestRegistrations = regs
                latestSettings = settings
                latestPrivacyUnlocked = privacyUnlocked
                evictHiddenOrRemovedFromMemory(regs, settings, privacyUnlocked)
            }
        }
    }

    fun observeIncludedFolders(): Flow<List<IncludedNetworkGalleryFolderEntity>> = dao.observeAll()

    fun observeRegistration(mountId: String, remotePath: String): Flow<IncludedNetworkGalleryFolderEntity?> {
        val normPath = ExplorerPathUtils.normalizePath(remotePath)
        return dao.observeAll().map { list ->
            list.firstOrNull {
                it.mountId == mountId && ExplorerPathUtils.normalizePath(it.remotePath) == normPath
            }
        }.distinctUntilChanged()
    }

    suspend fun findRegistration(mountId: String, remotePath: String): IncludedNetworkGalleryFolderEntity? =
        withContext(ioDispatcher) {
            val normPath = ExplorerPathUtils.normalizePath(remotePath)
            dao.getAll().firstOrNull {
                it.mountId == mountId && ExplorerPathUtils.normalizePath(it.remotePath) == normPath
            }
        }

    suspend fun findRegistrationById(folderId: String): IncludedNetworkGalleryFolderEntity? =
        withContext(ioDispatcher) { dao.getById(folderId) }

    suspend fun buildCanonicalRootUri(mountId: String, remotePath: String): String {
        val (mount, fs) = resolveFileSystemAndMount(mountId)
        val provider = mount?.providerType ?: fs?.providerType ?: ExplorerProviderType.SMB
        return if (LanGalleryDiscoveryScanner.isEligibleNetworkProvider(provider)) {
            RemoteStreamUri.build(provider, mountId, remotePath)
        } else {
            "smb://$mountId${ExplorerPathUtils.normalizePath(remotePath)}"
        }
    }

    suspend fun includeOrUpdateFolder(
        mountId: String,
        remotePath: String,
        serverId: String,
        protocolLabel: String,
        serverDisplayName: String,
        customDisplayName: String,
        includeSubfolders: Boolean,
        tieToHiddenToggle: Boolean,
        preGenerateThumbnails: Boolean,
        existingFolderId: String? = null
    ): IncludedNetworkGalleryFolderEntity = withContext(ioDispatcher) {
        val normPath = ExplorerPathUtils.normalizePath(remotePath)
        val rootUri = buildCanonicalRootUri(mountId, normPath)
        val folderId = existingFolderId?.takeIf { it.isNotBlank() }
            ?: dao.getByRootUri(rootUri)?.folderId
            ?: LanGalleryIds.deterministicFolderId(rootUri)
        val existing = dao.getById(folderId)
        val cleanDisplayName = customDisplayName.trim().ifBlank {
            LanGalleryDiscoveryScanner.defaultDisplayNameFor(normPath, serverDisplayName)
        }
        val entity = IncludedNetworkGalleryFolderEntity(
            folderId = folderId,
            rootUri = rootUri,
            mountId = mountId,
            remotePath = normPath,
            serverId = serverId.ifBlank { mountId },
            protocolLabel = protocolLabel.ifBlank { "LAN" },
            serverDisplayName = serverDisplayName.trim(),
            customDisplayName = cleanDisplayName,
            includeSubfolders = includeSubfolders,
            tieToHiddenToggle = tieToHiddenToggle,
            addedAtMs = existing?.addedAtMs ?: clockMs(),
            lastSyncedAtMs = existing?.lastSyncedAtMs ?: 0L,
            cachedItemCount = existing?.cachedItemCount ?: 0,
            cachedSubfolderCount = existing?.cachedSubfolderCount ?: 0,
            cachedCoverRelativePath = existing?.cachedCoverRelativePath.orEmpty(),
            cachedCoverIsVideo = existing?.cachedCoverIsVideo ?: false,
            cachedCoverSizeBytes = existing?.cachedCoverSizeBytes ?: 0L,
            cachedCoverModifiedMs = existing?.cachedCoverModifiedMs ?: 0L,
            cachedAlbumsJson = existing?.cachedAlbumsJson.orEmpty()
        )
        dao.upsert(entity)
        val updatedRegs = dao.getAll()
        latestRegistrations = updatedRegs
        evictHiddenOrRemovedFromMemory(updatedRegs, latestSettings, latestPrivacyUnlocked)
        if (isEntityCurrentlyVisible(entity, latestSettings, latestPrivacyUnlocked)) {
            refreshFolder(entity.folderId)
        } else {
            // Update snapshot without leaking hidden-tied entry.
            persistUnlockedSnapshot(updatedRegs, _liveAlbumsByFolderId.value)
        }
        if (preGenerateThumbnails) {
            enqueuePreGenerateThumbnailsInternal(entity)
        }
        entity
    }

    suspend fun removeFolder(folderId: String) = withContext(ioDispatcher) {
        dao.deleteById(folderId)
        val updatedRegs = dao.getAll()
        latestRegistrations = updatedRegs
        evictFolderFromMemory(folderId)
        persistUnlockedSnapshot(updatedRegs, _liveAlbumsByFolderId.value)
    }

    suspend fun setTieToHiddenToggle(folderId: String, tieToHidden: Boolean) = withContext(ioDispatcher) {
        val current = dao.getById(folderId) ?: return@withContext
        val updatedSummaries = LanGalleryAlbumsJsonCodec.decode(current.cachedAlbumsJson)
            .map { it.copy(tieToHiddenToggle = tieToHidden) }
        val updated = current.copy(
            tieToHiddenToggle = tieToHidden,
            cachedAlbumsJson = if (updatedSummaries.isEmpty()) current.cachedAlbumsJson else LanGalleryAlbumsJsonCodec.encode(updatedSummaries)
        )
        dao.upsert(updated)
        val updatedRegs = dao.getAll()
        latestRegistrations = updatedRegs
        if (isEntityCurrentlyVisible(updated, latestSettings, latestPrivacyUnlocked)) {
            if (updatedSummaries.isNotEmpty()) {
                _liveAlbumsByFolderId.update { it + (folderId to updatedSummaries) }
            }
        } else {
            evictFolderFromMemory(folderId)
        }
        persistUnlockedSnapshot(updatedRegs, _liveAlbumsByFolderId.value)
    }

    fun enqueuePreGenerateThumbnails(folderId: String) {
        scope.launch(ioDispatcher) {
            val entity = dao.getById(folderId) ?: return@launch
            enqueuePreGenerateThumbnailsInternal(entity)
        }
    }

    fun enqueuePreGenerateThumbnailsForAlbum(bucketId: String) {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return
        val sub = LanGalleryIds.parseSubPath(bucketId)
        scope.launch(ioDispatcher) {
            val entity = dao.getById(regId) ?: return@launch
            val path = if (sub.isBlank()) {
                entity.remotePath
            } else {
                ExplorerPathUtils.normalizePath("${entity.remotePath.trimEnd('/')}/$sub")
            }
            val (mount, _) = resolveFileSystemAndMount(entity.mountId)
            val provider = mount?.providerType ?: providerFromLabel(entity.protocolLabel)
            enqueueThumbnailsJob?.invoke(
                entity.mountId,
                provider,
                path,
                entity.customDisplayName,
                formatLanServerBadge(entity.protocolLabel, entity.serverDisplayName)
            )
        }
    }

    private suspend fun enqueuePreGenerateThumbnailsInternal(entity: IncludedNetworkGalleryFolderEntity) {
        val (mount, _) = resolveFileSystemAndMount(entity.mountId)
        val provider = mount?.providerType ?: providerFromLabel(entity.protocolLabel)
        enqueueThumbnailsJob?.invoke(
            entity.mountId,
            provider,
            entity.remotePath,
            entity.customDisplayName,
            formatLanServerBadge(entity.protocolLabel, entity.serverDisplayName)
        )
    }

    suspend fun refreshAllVisible() = withContext(ioDispatcher) {
        refreshMutex.withLock {
            val regs = dao.getAll()
            latestRegistrations = regs
            val settings = latestSettings
            val unlocked = latestPrivacyUnlocked
            for (reg in regs) {
                if (isEntityCurrentlyVisible(reg, settings, unlocked)) {
                    refreshSingleInternal(reg)
                }
            }
        }
    }

    suspend fun refreshFolder(folderId: String) = withContext(ioDispatcher) {
        refreshMutex.withLock {
            val reg = dao.getById(folderId) ?: return@withLock
            if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) {
                evictFolderFromMemory(folderId)
                return@withLock
            }
            refreshSingleInternal(reg)
        }
    }

    suspend fun refreshAlbum(bucketId: String) = withContext(ioDispatcher) {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return@withContext
        albumNodesCache.remove(bucketId)
        _albumRefreshNonce.update { it + 1L }
        refreshFolder(regId)
    }

    private suspend fun refreshSingleInternal(reg: IncludedNetworkGalleryFolderEntity) {
        if (!isLocalNetworkPermissionGranted()) {
            _offlineFolderIds.update { it + reg.folderId }
            loadCachedIntoMemoryIfVisible(reg)
            return
        }
        val (mount, fs) = resolveFileSystemAndMount(reg.mountId)
        if (fs == null || !isMountCurrentlyReachable(mount)) {
            _offlineFolderIds.update { it + reg.folderId }
            loadCachedIntoMemoryIfVisible(reg)
            return
        }
        val discovered = runCatching {
            LanGalleryDiscoveryScanner.discoverAlbums(
                registration = reg,
                fileSystem = fs,
                thumbnailsRootFolderPath = latestSettings.thumbnailsRootFolderPath
            )
        }.getOrNull()

        if (discovered == null) {
            _offlineFolderIds.update { it + reg.folderId }
            loadCachedIntoMemoryIfVisible(reg)
            return
        }

        _offlineFolderIds.update { it - reg.folderId }
        val totalItems = discovered.sumOf { it.itemCount }
        val firstCover = discovered.firstOrNull { it.coverRelativePath.isNotBlank() }
        val updatedEntity = reg.copy(
            lastSyncedAtMs = clockMs(),
            cachedItemCount = totalItems,
            cachedSubfolderCount = (discovered.size - 1).coerceAtLeast(0),
            cachedCoverRelativePath = firstCover?.coverRelativePath.orEmpty(),
            cachedCoverIsVideo = firstCover?.coverIsVideo ?: false,
            cachedCoverSizeBytes = firstCover?.coverSizeBytes ?: 0L,
            cachedCoverModifiedMs = firstCover?.coverModifiedMs ?: 0L,
            cachedAlbumsJson = LanGalleryAlbumsJsonCodec.encode(discovered)
        )
        dao.upsert(updatedEntity)
        latestRegistrations = dao.getAll()
        if (isEntityCurrentlyVisible(updatedEntity, latestSettings, latestPrivacyUnlocked)) {
            _liveAlbumsByFolderId.update { it + (reg.folderId to discovered) }
            persistUnlockedSnapshot(latestRegistrations, _liveAlbumsByFolderId.value)
        } else {
            evictFolderFromMemory(reg.folderId)
        }
    }

    private fun loadCachedIntoMemoryIfVisible(reg: IncludedNetworkGalleryFolderEntity) {
        if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) return
        val cached = decodeOrSynthesizeCachedAlbums(reg)
        if (cached.isNotEmpty() && _liveAlbumsByFolderId.value[reg.folderId].isNullOrEmpty()) {
            _liveAlbumsByFolderId.update { it + (reg.folderId to cached) }
        }
    }

    fun observeVisibleLanFolders(
        searchQuery: String = "",
        sortOption: GallerySortOption = GallerySortOption.NAME_ASC
    ): Flow<List<GalleryFolder>> = combine(
        dao.observeAll(),
        settingsFlow,
        privacyUnlockedFlow,
        _liveAlbumsByFolderId,
        _offlineFolderIds
    ) { regs, settings, privacyUnlocked, liveMap, offlineSet ->
        val query = searchQuery.trim().lowercase(Locale.US)
        val result = ArrayList<GalleryFolder>()
        for (reg in regs) {
            if (!isEntityCurrentlyVisible(reg, settings, privacyUnlocked)) continue
            val summaries = liveMap[reg.folderId].takeUnless { it.isNullOrEmpty() }
                ?: decodeOrSynthesizeCachedAlbums(reg)
            val isOffline = reg.folderId in offlineSet
            for (summary in summaries) {
                if (query.isNotEmpty()) {
                    val matches = summary.displayName.lowercase(Locale.US).contains(query) ||
                        summary.serverDisplayName.lowercase(Locale.US).contains(query) ||
                        summary.protocolLabel.lowercase(Locale.US).contains(query)
                    if (!matches) continue
                }
                result.add(summary.toGalleryFolder(isOfflineCached = isOffline || summary.isOfflineCached))
            }
        }
        sortLanFolders(result, sortOption)
    }.flowOn(ioDispatcher)

    fun observeVisibleLanMediaItems(
        filter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        searchQuery: String = ""
    ): Flow<List<GalleryMediaItem>> = combine(
        dao.observeAll(),
        settingsFlow,
        privacyUnlockedFlow,
        _cachedVisibleMediaItems
    ) { regs, settings, privacyUnlocked, cachedMap ->
        val query = searchQuery.trim().lowercase(Locale.US)
        val out = ArrayList<GalleryMediaItem>()
        for (reg in regs) {
            if (!isEntityCurrentlyVisible(reg, settings, privacyUnlocked)) continue
            val matchingKeys = cachedMap.keys.filter { LanGalleryIds.parseRegistrationFolderId(it) == reg.folderId }
            for (key in matchingKeys) {
                val items = cachedMap[key].orEmpty()
                for (item in items) {
                    if (!matchesFilterAndQuery(item, filter, query)) continue
                    out.add(item)
                }
            }
        }
        out
    }.flowOn(ioDispatcher)

    fun observeMediaInLanAlbum(
        bucketId: String,
        filter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        searchQuery: String = "",
        sortOption: GallerySortOption = GallerySortOption.DATE_DESC
    ): Flow<List<GalleryMediaItem>> = combine(
        dao.observeAll(),
        settingsFlow,
        privacyUnlockedFlow,
        _albumRefreshNonce
    ) { regs, settings, privacyUnlocked, _ ->
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId)
        val reg = regs.firstOrNull { it.folderId == regId }
        AlbumLoadTrigger(reg, settings, privacyUnlocked)
    }.distinctUntilChanged().let { triggerFlow ->
        flow {
            triggerFlow.collect { trigger ->
                val reg = trigger.reg
                if (reg == null || !isEntityCurrentlyVisible(reg, trigger.settings, trigger.privacyUnlocked)) {
                    albumNodesCache.remove(bucketId)
                    _cachedVisibleMediaItems.update { it - bucketId }
                    emit(emptyList())
                    return@collect
                }
                val albumPath = resolveAlbumRemotePath(reg, bucketId)
                val cachedNodes = albumNodesCache[bucketId]
                if (!cachedNodes.isNullOrEmpty()) {
                    val items = nodesToMediaItems(reg, bucketId, albumPath, cachedNodes)
                    emit(filterAndSortMediaItems(items, filter, searchQuery, sortOption))
                }
                if (!isLocalNetworkPermissionGranted()) {
                    if (cachedNodes.isNullOrEmpty()) emit(emptyList())
                    return@collect
                }
                val (mount, fs) = resolveFileSystemAndMount(reg.mountId)
                if (fs == null || !isMountCurrentlyReachable(mount)) {
                    if (cachedNodes.isNullOrEmpty()) emit(emptyList())
                    return@collect
                }
                val listed = runCatching { fs.listDirectory(albumPath, includeHidden = false) }.getOrNull()
                if (listed == null) {
                    _offlineFolderIds.update { it + reg.folderId }
                    if (cachedNodes.isNullOrEmpty()) emit(emptyList())
                    return@collect
                }
                _offlineFolderIds.update { it - reg.folderId }
                val mediaOnlyNodes = listed.filter(LanGalleryDiscoveryScanner::isSupportedGalleryMediaNode)
                if (isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) {
                    albumNodesCache[bucketId] = mediaOnlyNodes
                    val items = nodesToMediaItems(reg, bucketId, albumPath, mediaOnlyNodes)
                    _cachedVisibleMediaItems.update { it + (bucketId to items) }
                    emit(filterAndSortMediaItems(items, filter, searchQuery, sortOption))
                } else {
                    albumNodesCache.remove(bucketId)
                    _cachedVisibleMediaItems.update { it - bucketId }
                    emit(emptyList())
                }
            }
        }
    }.flowOn(ioDispatcher)

    fun resolveAlbumDisplayName(bucketId: String): String? {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return null
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return null
        if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) return null
        val summary = _liveAlbumsByFolderId.value[regId]?.firstOrNull { it.bucketId == bucketId }
        if (summary != null) return summary.displayName
        val sub = LanGalleryIds.parseSubPath(bucketId)
        val base = reg.customDisplayName.ifBlank {
            LanGalleryDiscoveryScanner.defaultDisplayNameFor(reg.remotePath, reg.serverDisplayName)
        }
        return if (sub.isBlank()) base else "$base / ${sub.substringAfterLast('/')}"
    }

    fun resolveAlbumMountAndPath(bucketId: String): Pair<String, String>? {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return null
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return null
        if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) return null
        return reg.mountId to resolveAlbumRemotePath(reg, bucketId)
    }

    fun isLanBucketPermitted(
        bucketId: String?,
        settings: AppSettings = latestSettings,
        isPrivacyUnlocked: Boolean = latestPrivacyUnlocked
    ): Boolean {
        if (bucketId == null || !bucketId.startsWith(LAN_BUCKET_PREFIX)) return true
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return false
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return false
        return isEntityCurrentlyVisible(reg, settings, isPrivacyUnlocked)
    }

    fun isRemoteMediaUriPermitted(
        uriString: String?,
        settings: AppSettings = latestSettings,
        isPrivacyUnlocked: Boolean = latestPrivacyUnlocked
    ): Boolean {
        if (uriString.isNullOrBlank()) return true
        val parsed = RemoteStreamUri.parse(uriString) ?: return true
        val normItemPath = ExplorerPathUtils.normalizePath(parsed.virtualPath)
        val regs = latestRegistrations
        var matchedAny = false
        for (reg in regs) {
            if (reg.mountId != parsed.mountId) continue
            val normRoot = ExplorerPathUtils.normalizePath(reg.remotePath)
            if (ExplorerPathUtils.isSameOrDescendantPath(normRoot, normItemPath)) {
                matchedAny = true
                if (!isEntityCurrentlyVisible(reg, settings, isPrivacyUnlocked)) {
                    return false
                }
            }
        }
        if (!matchedAny) {
            // Unregistered remote URI still honors global HIDE_ALL / TIE_ALL policies.
            if (settings.lanGalleryVisibilityPolicy == com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.HIDE_ALL_LAN_FOLDERS) {
                return false
            }
            if (settings.lanGalleryVisibilityPolicy == com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE) {
                return LanGalleryVisibilityEvaluator.isEffectiveHiddenUnlocked(
                    showHiddenFolders = settings.showHiddenFolders,
                    isHiddenFoldersFeatureEnabled = settings.isHiddenFoldersFeatureEnabled,
                    requirePrivacyAuth = settings.requirePrivacyAuth,
                    isPrivacyUnlocked = isPrivacyUnlocked
                )
            }
        }
        return true
    }

    fun createViewerSessionForLanAlbum(bucketId: String, tappedItemId: String): Pair<String, String>? {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return null
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return null
        if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) return null
        val nodes = albumNodesCache[bucketId].orEmpty()
        if (nodes.isEmpty()) return null
        val tappedNode = nodes.firstOrNull { ExplorerMediaGalleryBridge.nodeItemId(it) == tappedItemId }
            ?: nodes.firstOrNull { ExplorerMediaGalleryBridge.isVisualMedia(it) }
            ?: return null
        val albumPath = resolveAlbumRemotePath(reg, bucketId)
        val isGated = LanGalleryVisibilityEvaluator.isFolderGatedByHiddenToggle(
            tieToHiddenToggle = reg.tieToHiddenToggle,
            policy = latestSettings.lanGalleryVisibilityPolicy
        )
        val session = ExplorerMediaGalleryBridge.createSession(
            sourceTabId = "gallery:$bucketId",
            mountId = reg.mountId,
            folderPath = albumPath,
            folderNodes = nodes,
            tappedNode = tappedNode,
            hasNomediaSentinel = isGated
        ) ?: return null
        ViewerReturnScrollCoordinator.Default.setActiveScopeAlias(
            aliasKey = session.sessionId,
            realScopeKey = "gallery:folder:$bucketId"
        )
        return session.sessionId to session.initialItemId
    }

    private fun isEntityCurrentlyVisible(
        entity: IncludedNetworkGalleryFolderEntity,
        settings: AppSettings,
        privacyUnlocked: Boolean
    ): Boolean {
        val effectiveHidden = LanGalleryVisibilityEvaluator.isEffectiveHiddenUnlocked(
            showHiddenFolders = settings.showHiddenFolders,
            isHiddenFoldersFeatureEnabled = settings.isHiddenFoldersFeatureEnabled,
            requirePrivacyAuth = settings.requirePrivacyAuth,
            isPrivacyUnlocked = privacyUnlocked
        )
        return LanGalleryVisibilityEvaluator.isFolderVisible(
            tieToHiddenToggle = entity.tieToHiddenToggle,
            policy = settings.lanGalleryVisibilityPolicy,
            showUnlockedLanFolders = settings.showUnlockedLanFolders,
            effectiveHiddenUnlocked = effectiveHidden,
            remoteFeatureEnabled = settings.showAllFeatures || settings.hasAnyVisibleRemoteStorageFeature()
        )
    }

    private fun evictHiddenOrRemovedFromMemory(
        regs: List<IncludedNetworkGalleryFolderEntity>,
        settings: AppSettings,
        privacyUnlocked: Boolean
    ) {
        val permittedIds = HashSet<String>()
        for (reg in regs) {
            if (isEntityCurrentlyVisible(reg, settings, privacyUnlocked)) {
                permittedIds.add(reg.folderId)
            }
        }
        val currentLiveIds = _liveAlbumsByFolderId.value.keys
        val toEvict = currentLiveIds.filterNot { it in permittedIds }
        for (evictId in toEvict) {
            evictFolderFromMemory(evictId)
        }
        // Also evict any cached album nodes or viewer sessions for non-permitted registrations.
        val cachedKeys = synchronized(albumNodesCache) { albumNodesCache.keys.toList() }
        for (key in cachedKeys) {
            val regId = LanGalleryIds.parseRegistrationFolderId(key)
            if (regId == null || regId !in permittedIds) {
                albumNodesCache.remove(key)
                _cachedVisibleMediaItems.update { it - key }
            }
        }
        for (reg in regs) {
            if (reg.folderId !in permittedIds) {
                ExplorerMediaGalleryBridge.evictSessionsMatchingPrefix("gallery:$LAN_BUCKET_PREFIX${reg.folderId}")
            }
        }
    }

    private fun evictFolderFromMemory(folderId: String) {
        _liveAlbumsByFolderId.update { it - folderId }
        val cachedKeys = synchronized(albumNodesCache) {
            albumNodesCache.keys.filter { LanGalleryIds.parseRegistrationFolderId(it) == folderId }
        }
        for (key in cachedKeys) {
            albumNodesCache.remove(key)
        }
        _cachedVisibleMediaItems.update { map ->
            map.filterKeys { LanGalleryIds.parseRegistrationFolderId(it) != folderId }
        }
        ExplorerMediaGalleryBridge.evictSessionsMatchingPrefix("gallery:$LAN_BUCKET_PREFIX$folderId")
    }

    private fun persistUnlockedSnapshot(
        regs: List<IncludedNetworkGalleryFolderEntity>,
        liveMap: Map<String, List<LanGalleryAlbumSummary>>
    ) {
        val unlockedAlbums = ArrayList<LanGalleryAlbumSummary>()
        for (reg in regs) {
            if (reg.tieToHiddenToggle) continue
            val summaries = liveMap[reg.folderId].takeUnless { it.isNullOrEmpty() }
                ?: decodeOrSynthesizeCachedAlbums(reg)
            unlockedAlbums.addAll(summaries.filterNot { it.tieToHiddenToggle })
        }
        snapshotCache.writeUnlockedSnapshot(unlockedAlbums)
    }

    private fun decodeOrSynthesizeCachedAlbums(reg: IncludedNetworkGalleryFolderEntity): List<LanGalleryAlbumSummary> =
        LanGalleryMappers.decodeOrSynthesizeCachedAlbums(reg, reg.folderId in _offlineFolderIds.value)

    private fun LanGalleryAlbumSummary.toGalleryFolder(isOfflineCached: Boolean): GalleryFolder =
        toGalleryFolder(isOfflineCached, uriParser)

    private fun nodesToMediaItems(
        reg: IncludedNetworkGalleryFolderEntity,
        bucketId: String,
        albumPath: String,
        nodes: List<ExplorerNode>
    ): List<GalleryMediaItem> =
        LanGalleryMappers.nodesToMediaItems(
            reg = reg,
            bucketId = bucketId,
            albumPath = albumPath,
            nodes = nodes,
            allowRemote = reg.folderId !in _offlineFolderIds.value,
            uriParser = uriParser
        )

    private fun resolveAlbumRemotePath(reg: IncludedNetworkGalleryFolderEntity, bucketId: String): String =
        LanGalleryMappers.resolveAlbumRemotePath(reg, bucketId)

    private fun sortLanFolders(folders: List<GalleryFolder>, sortOption: GallerySortOption): List<GalleryFolder> =
        LanGalleryMappers.sortLanFolders(folders, sortOption)

    private fun matchesFilterAndQuery(
        item: GalleryMediaItem,
        filter: GalleryMediaFilter,
        queryLower: String
    ): Boolean = LanGalleryMappers.matchesFilterAndQuery(item, filter, queryLower)

    private fun filterAndSortMediaItems(
        items: List<GalleryMediaItem>,
        filter: GalleryMediaFilter,
        searchQuery: String,
        sortOption: GallerySortOption
    ): List<GalleryMediaItem> = LanGalleryMappers.filterAndSortMediaItems(items, filter, searchQuery, sortOption)

    private fun providerFromLabel(label: String): ExplorerProviderType =
        LanGalleryMappers.providerFromLabel(label)

    private data class AlbumLoadTrigger(
        val reg: IncludedNetworkGalleryFolderEntity?,
        val settings: AppSettings,
        val privacyUnlocked: Boolean
    )

    companion object {
        private const val MAX_CACHED_ALBUM_LISTINGS = 16
    }
}
