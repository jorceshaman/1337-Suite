package com.danielsapps.suite1337.core.gallery.lan

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.gallery.GalleryFolder
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortComparators
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.lan.LanGalleryMappers.toGalleryFolder
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.LanGalleryVisibilityPolicy
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderDao
import com.danielsapps.suite1337.data.local.IncludedNetworkGalleryFolderEntity
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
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
 * - Room persistence (`IncludedNetworkGalleryFolderDao`) with canonical SMB identity healing,
 * - Zero-trace visibility evaluation (`showHiddenFolders` + `PrivacyLockManager` + `LanGalleryVisibilityPolicy`),
 * - `< 100 ms` cold-start unlocked snapshot cache (`filesDir/lan_gallery_albums_snapshot.json`),
 * - Credential-aware `Dispatchers.IO` BFS subfolder discovery (`Semaphore(4)`), offline/retry fallback,
 * - Isolated `ExplorerThumbnailRequest` generation hitting Explorer's `thumbs.1337db` directly.
 */
@OptIn(FlowPreview::class)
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
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val awaitCredentialsReady: suspend () -> Unit = {},
    private val mirroredThumbDbStoreProvider: (() -> MirroredThumbDbStore?)? = null,
    private val canonicalServerLabelProvider: ((mountId: String) -> String)? = null,
    private val serverConfigsProvider: (() -> Pair<Map<RemoteServiceId, RemoteServiceConfig>, List<SavedRemoteServerProfile>>)? = null,
    private val retriggerFlow: Flow<Any>? = null
) {
    private val refreshMutex = Mutex()

    @Volatile private var latestSettings: AppSettings = AppSettings()
    @Volatile private var latestPrivacyUnlocked: Boolean = false
    @Volatile private var latestRegistrations: List<IncludedNetworkGalleryFolderEntity> = emptyList()
    @Volatile private var lastVisibleRegIds: Set<String> = emptySet()

    private val _liveAlbumsByFolderId = MutableStateFlow<Map<String, List<LanGalleryAlbumSummary>>>(emptyMap())
    private val _offlineFolderIds = MutableStateFlow<Set<String>>(emptySet())
    private val _syncErrorFolderIds = MutableStateFlow<Set<String>>(emptySet())
    private val _albumRefreshNonce = MutableStateFlow(0L)
    private val _albumSubdirsVersion = MutableStateFlow(0L)

    private val albumNodesCache: MutableMap<String, List<ExplorerNode>> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, List<ExplorerNode>>(16, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ExplorerNode>>?): Boolean =
                    size > MAX_CACHED_ALBUM_LISTINGS
            }
        )
    private val albumSubdirsCache: MutableMap<String, List<ExplorerNode>> =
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
            combine(dao.observeAll(), settingsFlow, privacyUnlockedFlow) { regs, settings, privacyUnlocked ->
                Triple(regs, settings, privacyUnlocked)
            }.collect { (regs, settings, privacyUnlocked) ->
                latestRegistrations = regs
                latestSettings = settings
                latestPrivacyUnlocked = privacyUnlocked
                val nowVisible = regs.filter { isEntityCurrentlyVisible(it, settings, privacyUnlocked) }
                    .mapTo(HashSet()) { it.folderId }
                val newlyVisible = nowVisible - lastVisibleRegIds
                lastVisibleRegIds = nowVisible
                evictHiddenOrRemovedFromMemory(regs, settings, privacyUnlocked)
                if (newlyVisible.isNotEmpty()) {
                    newlyVisible.forEach { folderId ->
                        scope.launch(ioDispatcher) { runCatching { refreshFolder(folderId) } }
                    }
                }
            }
        }
        retriggerFlow?.let { triggers ->
            scope.launch(ioDispatcher) {
                triggers.drop(1).debounce(250L).collect {
                    runCatching { refreshAllVisible() }
                }
            }
        }
    }

    fun observeIncludedFolders(): Flow<List<IncludedNetworkGalleryFolderEntity>> = dao.observeAll()

    fun currentHiddenTiedRoots(): Set<String> =
        latestRegistrations.asSequence()
            .filter { it.tieToHiddenToggle }
            .flatMap { sequenceOf(it.rootUri, it.remotePath) }
            .filter { it.isNotBlank() }
            .toSet()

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

    suspend fun repairPersistedRegistrationsAndSnapshot() = withContext(ioDispatcher) {
        awaitCredentialsReady()
        val (primary, extras) = serverConfigsProvider?.invoke() ?: (emptyMap<RemoteServiceId, RemoteServiceConfig>() to emptyList())
        val repaired = LanGalleryRepairAndSubfolders.repairPersistedRegistrationsAndSnapshot(
            dao = dao,
            snapshotCache = snapshotCache,
            primaryConfigs = primary,
            extraProfiles = extras,
            canonicalServerLabelProvider = canonicalServerLabelProvider
        )
        latestRegistrations = repaired
        evictHiddenOrRemovedFromMemory(repaired, latestSettings, latestPrivacyUnlocked)
    }

    suspend fun buildCanonicalRootUri(mountId: String, remotePath: String): String {
        val (mount, fs) = resolveFileSystemAndMount(mountId)
        val provider = mount?.providerType ?: fs?.providerType ?: ExplorerProviderType.SMB
        val (primary, extras) = serverConfigsProvider?.invoke() ?: (emptyMap<RemoteServiceId, RemoteServiceConfig>() to emptyList())
        val cleanMount = mount?.mountId ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(mountId).ifBlank { mountId }
        val cleanPath = ExplorerPathUtils.normalizePath(remotePath).let { if (it.length > 1) it.trimEnd('/') else it }
        val rawUri = if (LanGalleryDiscoveryScanner.isEligibleNetworkProvider(provider)) {
            RemoteStreamUri.build(provider, cleanMount, cleanPath)
        } else {
            "smb://$cleanMount$cleanPath"
        }
        return RemoteCanonicalIdentity.canonicalizeRemoteUri(
            rawUri = rawUri,
            primaryConfigs = primary,
            extraProfiles = extras,
            preferredService = RemoteCanonicalIdentity.providerToServiceId(provider)
        )?.canonicalUri ?: rawUri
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
        awaitCredentialsReady()
        val (primary, extras) = serverConfigsProvider?.invoke() ?: (emptyMap<RemoteServiceId, RemoteServiceConfig>() to emptyList())
        val provider = LanGalleryMappers.providerFromLabel(protocolLabel)
        val cleanInputMount = RemoteCanonicalIdentity.stripProtocolBadgePrefix(mountId).ifBlank { mountId }
        val cleanNormPath = ExplorerPathUtils.normalizePath(remotePath).let { if (it.length > 1) it.trimEnd('/') else it }
        val rawUri = RemoteStreamUri.build(provider, cleanInputMount, cleanNormPath)
        val canon = RemoteCanonicalIdentity.canonicalizeRemoteUri(
            rawUri = rawUri,
            primaryConfigs = primary,
            extraProfiles = extras,
            preferredService = RemoteCanonicalIdentity.providerToServiceId(provider)
        )
        val finalMountId = canon?.canonicalMountId ?: cleanInputMount
        val finalPath = canon?.normalizedVirtualPath ?: cleanNormPath
        val rootUri = canon?.canonicalUri ?: buildCanonicalRootUri(finalMountId, finalPath)
        val finalServerDisplay = canonicalServerLabelProvider?.invoke(finalMountId)?.takeIf { it.isNotBlank() }
            ?: canon?.canonicalServerSegment?.takeIf { it.isNotBlank() }
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(serverDisplayName)
        val finalServerId = canon?.canonicalMountId
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(serverId).ifBlank { finalMountId }

        val folderId = existingFolderId?.takeIf { it.isNotBlank() }
            ?: dao.getByRootUri(rootUri)?.folderId
            ?: LanGalleryIds.deterministicFolderId(rootUri)
        val existing = dao.getById(folderId)
        val cleanDisplayName = customDisplayName.trim().ifBlank {
            LanGalleryDiscoveryScanner.defaultDisplayNameFor(finalPath, finalServerDisplay)
        }
        val entity = IncludedNetworkGalleryFolderEntity(
            folderId = folderId,
            rootUri = rootUri,
            mountId = finalMountId,
            remotePath = finalPath,
            serverId = finalServerId,
            protocolLabel = RemoteCanonicalIdentity.stripProtocolBadgePrefix(protocolLabel).ifBlank { "LAN" },
            serverDisplayName = finalServerDisplay,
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
        val willRefreshDirectly = isEntityCurrentlyVisible(entity, latestSettings, latestPrivacyUnlocked)
        if (willRefreshDirectly) {
            lastVisibleRegIds = lastVisibleRegIds + entity.folderId
        }
        dao.upsert(entity)
        val updatedRegs = dao.getAll()
        latestRegistrations = updatedRegs
        evictHiddenOrRemovedFromMemory(updatedRegs, latestSettings, latestPrivacyUnlocked)
        if (willRefreshDirectly) {
            refreshFolder(entity.folderId)
        } else {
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
            if (updatedSummaries.isNotEmpty()) _liveAlbumsByFolderId.update { it + (folderId to updatedSummaries) }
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
            val path = if (sub.isBlank()) entity.remotePath
            else ExplorerPathUtils.normalizePath("${entity.remotePath.trimEnd('/')}/$sub")
            val (mount, _) = resolveFileSystemAndMount(entity.mountId)
            val provider = mount?.providerType ?: LanGalleryMappers.providerFromLabel(entity.protocolLabel)
            val cleanServer = canonicalServerLabelProvider?.invoke(entity.mountId)?.takeIf { it.isNotBlank() }
                ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(entity.serverDisplayName)
            enqueueThumbnailsJob?.invoke(entity.mountId, provider, path, entity.customDisplayName, cleanServer)
        }
    }

    private suspend fun enqueuePreGenerateThumbnailsInternal(entity: IncludedNetworkGalleryFolderEntity) {
        val (mount, _) = resolveFileSystemAndMount(entity.mountId)
        val provider = mount?.providerType ?: LanGalleryMappers.providerFromLabel(entity.protocolLabel)
        val cleanServer = canonicalServerLabelProvider?.invoke(entity.mountId)?.takeIf { it.isNotBlank() }
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(entity.serverDisplayName)
        enqueueThumbnailsJob?.invoke(entity.mountId, provider, entity.remotePath, entity.customDisplayName, cleanServer)
    }

    suspend fun refreshAllVisible() = withContext(ioDispatcher) {
        awaitCredentialsReady()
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
        awaitCredentialsReady()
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
        albumSubdirsCache.remove(bucketId)
        _albumRefreshNonce.update { it + 1L }
        refreshFolder(regId)
    }

    private suspend fun refreshSingleInternal(reg: IncludedNetworkGalleryFolderEntity) {
        val hasValidCached = reg.cachedItemCount > 0 ||
            !_liveAlbumsByFolderId.value[reg.folderId].isNullOrEmpty() &&
            _liveAlbumsByFolderId.value[reg.folderId]!!.any { it.itemCount > 0 }
        val markFailure: () -> Unit = {
            _offlineFolderIds.update { it + reg.folderId }
            if (!hasValidCached) _syncErrorFolderIds.update { it + reg.folderId }
            loadCachedIntoMemoryIfVisible(reg)
        }
        if (!isLocalNetworkPermissionGranted()) {
            markFailure(); return
        }
        val (mount, fs) = resolveFileSystemAndMount(reg.mountId)
        if (fs == null || !isMountCurrentlyReachable(mount)) {
            markFailure(); return
        }
        val effectiveHidden = isEffectiveHiddenUnlocked(latestSettings, latestPrivacyUnlocked)
        val cleanServer = canonicalServerLabelProvider?.invoke(reg.mountId)?.takeIf { it.isNotBlank() }
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(reg.serverDisplayName)
        val discovered = runCatching {
            LanGalleryDiscoveryScanner.discoverAlbums(
                registration = reg,
                fileSystem = fs,
                thumbnailsRootFolderPath = latestSettings.thumbnailsRootFolderPath,
                showHiddenFolders = effectiveHidden,
                mirroredThumbDbStore = mirroredThumbDbStoreProvider?.invoke(),
                canonicalServerLabel = cleanServer,
                onProgressAlbums = { partial ->
                    if (isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) {
                        _offlineFolderIds.update { it - reg.folderId }
                        _syncErrorFolderIds.update { it - reg.folderId }
                        _liveAlbumsByFolderId.update { it + (reg.folderId to partial) }
                    }
                },
                ioDispatcher = ioDispatcher
            )
        }.getOrNull()

        if (discovered == null) {
            markFailure(); return
        }

        _offlineFolderIds.update { it - reg.folderId }
        _syncErrorFolderIds.update { it - reg.folderId }
        val totalItems = discovered.sumOf { it.itemCount }
        val firstCover = discovered.firstOrNull { it.coverRelativePath.isNotBlank() }
        val updatedEntity = reg.copy(
            serverDisplayName = cleanServer,
            lastSyncedAtMs = clockMs(),
            cachedItemCount = totalItems,
            cachedSubfolderCount = if (discovered.size > 1) discovered.size else discovered.firstOrNull()?.childSubfolderCount ?: 0,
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
        combine(dao.observeAll(), settingsFlow, privacyUnlockedFlow) { r, s, u -> Triple(r, s, u) },
        combine(_liveAlbumsByFolderId, _offlineFolderIds, _syncErrorFolderIds) { l, o, e -> Triple(l, o, e) }
    ) { (regs, settings, privacyUnlocked), (liveMap, offlineSet, errorSet) ->
        val query = searchQuery.trim().lowercase(Locale.US)
        val result = ArrayList<GalleryFolder>()
        for (reg in regs) {
            if (!isEntityCurrentlyVisible(reg, settings, privacyUnlocked)) continue
            val summaries = liveMap[reg.folderId].takeUnless { it.isNullOrEmpty() }
                ?: decodeOrSynthesizeCachedAlbums(reg)
            val isOffline = reg.folderId in offlineSet
            val hasError = reg.folderId in errorSet
            for (summary in summaries) {
                if (query.isNotEmpty()) {
                    val matches = summary.displayName.lowercase(Locale.US).contains(query) ||
                        summary.serverDisplayName.lowercase(Locale.US).contains(query) ||
                        summary.protocolLabel.lowercase(Locale.US).contains(query)
                    if (!matches) continue
                }
                result.add(
                    with(LanGalleryMappers) {
                        summary.toGalleryFolder(
                            isOfflineCached = isOffline || summary.isOfflineCached,
                            uriParser = uriParser,
                            hasSyncError = hasError && summary.itemCount == 0
                        )
                    }
                )
            }
        }
        LanGalleryMappers.sortLanFolders(result, sortOption)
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
                for (item in cachedMap[key].orEmpty()) {
                    if (LanGalleryMappers.matchesFilterAndQuery(item, filter, query)) out.add(item)
                }
            }
        }
        out
    }.flowOn(ioDispatcher)

    fun observeChildSubfoldersInLanAlbum(bucketId: String): Flow<List<GalleryFolder>> = combine(
        combine(dao.observeAll(), settingsFlow, privacyUnlockedFlow) { r, s, u -> Triple(r, s, u) },
        combine(_liveAlbumsByFolderId, _offlineFolderIds, _albumSubdirsVersion) { l, o, _ -> l to o }
    ) { (regs, settings, privacyUnlocked), (liveMap, offlineSet) ->
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return@combine emptyList()
        val reg = regs.firstOrNull { it.folderId == regId } ?: return@combine emptyList()
        if (!isEntityCurrentlyVisible(reg, settings, privacyUnlocked)) return@combine emptyList()
        val summaries = liveMap[reg.folderId].takeUnless { it.isNullOrEmpty() }
            ?: decodeOrSynthesizeCachedAlbums(reg)
        val cleanServer = canonicalServerLabelProvider?.invoke(reg.mountId)?.takeIf { it.isNotBlank() }
            ?: RemoteCanonicalIdentity.stripProtocolBadgePrefix(reg.serverDisplayName)
        LanGalleryRepairAndSubfolders.buildChildSubfolderCards(
            reg = reg,
            currentBucketId = bucketId,
            cachedDirectChildDirs = albumSubdirsCache[bucketId].orEmpty(),
            discoveredSummaries = summaries,
            isOffline = reg.folderId in offlineSet,
            mirroredThumbDbStore = mirroredThumbDbStoreProvider?.invoke(),
            canonicalServerLabel = cleanServer,
            uriParser = uriParser,
            sortOption = settings.sortOption
        )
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
                    albumSubdirsCache.remove(bucketId)
                    _albumSubdirsVersion.update { it + 1L }
                    _cachedVisibleMediaItems.update { it - bucketId }
                    emit(emptyList())
                    return@collect
                }
                awaitCredentialsReady()
                val albumPath = LanGalleryMappers.resolveAlbumRemotePath(reg, bucketId)
                val cachedNodes = albumNodesCache[bucketId]
                if (!cachedNodes.isNullOrEmpty()) {
                    val items = LanGalleryMappers.nodesToMediaItems(
                        reg, bucketId, albumPath, cachedNodes, reg.folderId !in _offlineFolderIds.value, uriParser
                    )
                    emit(LanGalleryMappers.filterAndSortMediaItems(items, filter, searchQuery, sortOption))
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
                val effectiveHidden = isEffectiveHiddenUnlocked(trigger.settings, trigger.privacyUnlocked)
                val listed = runCatching { fs.listDirectory(albumPath, includeHidden = effectiveHidden) }.getOrNull()
                if (listed == null) {
                    _offlineFolderIds.update { it + reg.folderId }
                    if (cachedNodes.isNullOrEmpty()) emit(emptyList())
                    return@collect
                }
                _offlineFolderIds.update { it - reg.folderId }
                _syncErrorFolderIds.update { it - reg.folderId }
                val mediaOnlyNodes = listed.filter(LanGalleryDiscoveryScanner::isSupportedGalleryMediaNode)
                val childDirNodes = listed.filter {
                    it.isDirectory && !LanGalleryDiscoveryScanner.shouldSkipSubfolder(
                        it.name, it.path, trigger.settings.thumbnailsRootFolderPath, effectiveHidden
                    )
                }
                if (isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) {
                    albumNodesCache[bucketId] = mediaOnlyNodes
                    albumSubdirsCache[bucketId] = childDirNodes
                    _albumSubdirsVersion.update { it + 1L }
                    val items = LanGalleryMappers.nodesToMediaItems(
                        reg, bucketId, albumPath, mediaOnlyNodes, true, uriParser
                    )
                    _cachedVisibleMediaItems.update { it + (bucketId to items) }
                    emit(LanGalleryMappers.filterAndSortMediaItems(items, filter, searchQuery, sortOption))
                } else {
                    albumNodesCache.remove(bucketId)
                    albumSubdirsCache.remove(bucketId)
                    _albumSubdirsVersion.update { it + 1L }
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
        return if (sub.isBlank()) {
            reg.customDisplayName.ifBlank {
                LanGalleryDiscoveryScanner.defaultDisplayNameFor(reg.remotePath, reg.serverDisplayName)
            }
        } else sub.substringAfterLast('/')
    }

    fun resolveRegistrationBaseName(bucketId: String): String? {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return null
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return null
        return reg.customDisplayName.ifBlank {
            LanGalleryDiscoveryScanner.defaultDisplayNameFor(reg.remotePath, reg.serverDisplayName)
        }
    }

    fun resolveAlbumMountAndPath(bucketId: String): Pair<String, String>? {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return null
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return null
        if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) return null
        return reg.mountId to LanGalleryMappers.resolveAlbumRemotePath(reg, bucketId)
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
        var matchedAny = false
        for (reg in latestRegistrations) {
            if (reg.mountId != parsed.mountId) continue
            val normRoot = ExplorerPathUtils.normalizePath(reg.remotePath)
            if (ExplorerPathUtils.isSameOrDescendantPath(normRoot, normItemPath)) {
                matchedAny = true
                if (!isEntityCurrentlyVisible(reg, settings, isPrivacyUnlocked)) return false
            }
        }
        if (!matchedAny) {
            if (settings.lanGalleryVisibilityPolicy == LanGalleryVisibilityPolicy.HIDE_ALL_LAN_FOLDERS) return false
            if (settings.lanGalleryVisibilityPolicy == LanGalleryVisibilityPolicy.TIE_ALL_TO_HIDDEN_TOGGLE) {
                return isEffectiveHiddenUnlocked(settings, isPrivacyUnlocked)
            }
        }
        return true
    }

    fun createViewerSessionForLanAlbum(
        bucketId: String,
        tappedItemId: String,
        sortedMediaItems: List<GalleryMediaItem>? = null,
        sortOption: GallerySortOption = latestSettings.sortOption,
        filter: GalleryMediaFilter = GalleryMediaFilter.ALL,
        searchQuery: String = ""
    ): Pair<String, String>? {
        val regId = LanGalleryIds.parseRegistrationFolderId(bucketId) ?: return null
        val reg = latestRegistrations.firstOrNull { it.folderId == regId } ?: return null
        if (!isEntityCurrentlyVisible(reg, latestSettings, latestPrivacyUnlocked)) return null
        val cachedNodes = albumNodesCache[bucketId].orEmpty()
        val albumPath = LanGalleryMappers.resolveAlbumRemotePath(reg, bucketId)
        val orderedNodes: List<ExplorerNode> = if (!sortedMediaItems.isNullOrEmpty()) {
            val cachedById = cachedNodes.associateBy { ExplorerMediaGalleryBridge.nodeItemId(it) }
            sortedMediaItems.mapNotNull { item ->
                (cachedById[item.id] ?: item.explorerThumbRequest?.node)
                    ?.takeIf(ExplorerMediaGalleryBridge::isVisualMedia)
            }
        } else {
            if (cachedNodes.isEmpty()) return null
            val queryLower = searchQuery.trim().lowercase(Locale.US)
            val visualCandidates = cachedNodes.filter(ExplorerMediaGalleryBridge::isVisualMedia)
            val filtered = if (filter == GalleryMediaFilter.ALL && queryLower.isEmpty()) {
                visualCandidates
            } else {
                val mappedItems = LanGalleryMappers.nodesToMediaItems(
                    reg, bucketId, albumPath, visualCandidates, reg.folderId !in _offlineFolderIds.value, uriParser
                )
                val keptIds = mappedItems
                    .filter { LanGalleryMappers.matchesFilterAndQuery(it, filter, queryLower) }
                    .mapTo(HashSet()) { it.id }
                visualCandidates.filter { ExplorerMediaGalleryBridge.nodeItemId(it) in keptIds }
            }
            GallerySortComparators.sortExplorerNodes(filtered, sortOption)
        }
        if (orderedNodes.isEmpty()) return null
        val tappedNode = orderedNodes.firstOrNull {
            ExplorerMediaGalleryBridge.nodeItemId(it) == tappedItemId ||
                ExplorerMediaGalleryBridge.canonicalStreamUriFor(it) == tappedItemId
        } ?: orderedNodes.firstOrNull()
            ?: return null
        val isGated = LanGalleryVisibilityEvaluator.isFolderGatedByHiddenToggle(
            tieToHiddenToggle = reg.tieToHiddenToggle,
            policy = latestSettings.lanGalleryVisibilityPolicy
        )
        val session = ExplorerMediaGalleryBridge.createSession(
            sourceTabId = "gallery:$bucketId",
            mountId = reg.mountId,
            folderPath = albumPath,
            folderNodes = orderedNodes,
            tappedNode = tappedNode,
            hasNomediaSentinel = isGated,
            sortComparator = GallerySortComparators.nodeComparator(sortOption),
            alreadySorted = true
        ) ?: return null
        ViewerReturnScrollCoordinator.Default.setActiveScopeAlias(
            aliasKey = session.sessionId,
            realScopeKey = "gallery:folder:$bucketId"
        )
        return session.sessionId to session.initialItemId
    }

    private fun isEffectiveHiddenUnlocked(settings: AppSettings, privacyUnlocked: Boolean): Boolean =
        LanGalleryVisibilityEvaluator.isEffectiveHiddenUnlocked(
            showHiddenFolders = settings.showHiddenFolders,
            isHiddenFoldersFeatureEnabled = settings.isHiddenFoldersFeatureEnabled,
            requirePrivacyAuth = settings.requirePrivacyAuth,
            isPrivacyUnlocked = privacyUnlocked
        )

    private fun isEntityCurrentlyVisible(
        entity: IncludedNetworkGalleryFolderEntity,
        settings: AppSettings,
        privacyUnlocked: Boolean
    ): Boolean = LanGalleryVisibilityEvaluator.isFolderVisible(
        tieToHiddenToggle = entity.tieToHiddenToggle,
        policy = settings.lanGalleryVisibilityPolicy,
        showUnlockedLanFolders = settings.showUnlockedLanFolders,
        effectiveHiddenUnlocked = isEffectiveHiddenUnlocked(settings, privacyUnlocked),
        remoteFeatureEnabled = settings.showAllFeatures || settings.hasAnyVisibleRemoteStorageFeature()
    )

    private fun evictHiddenOrRemovedFromMemory(
        regs: List<IncludedNetworkGalleryFolderEntity>,
        settings: AppSettings,
        privacyUnlocked: Boolean
    ) {
        val permittedIds = regs.filter { isEntityCurrentlyVisible(it, settings, privacyUnlocked) }
            .mapTo(HashSet()) { it.folderId }
        _liveAlbumsByFolderId.value.keys.filterNot { it in permittedIds }.forEach(::evictFolderFromMemory)
        val cachedKeys = synchronized(albumNodesCache) { albumNodesCache.keys.toList() }
        for (key in cachedKeys) {
            val regId = LanGalleryIds.parseRegistrationFolderId(key)
            if (regId == null || regId !in permittedIds) {
                albumNodesCache.remove(key)
                albumSubdirsCache.remove(key)
                _cachedVisibleMediaItems.update { it - key }
            }
        }
        regs.filter { it.folderId !in permittedIds }.forEach {
            ExplorerMediaGalleryBridge.evictSessionsMatchingPrefix("gallery:$LAN_BUCKET_PREFIX${it.folderId}")
        }
    }

    private fun evictFolderFromMemory(folderId: String) {
        _liveAlbumsByFolderId.update { it - folderId }
        synchronized(albumNodesCache) {
            albumNodesCache.keys.filter { LanGalleryIds.parseRegistrationFolderId(it) == folderId }
                .forEach { albumNodesCache.remove(it) }
        }
        synchronized(albumSubdirsCache) {
            albumSubdirsCache.keys.filter { LanGalleryIds.parseRegistrationFolderId(it) == folderId }
                .forEach { albumSubdirsCache.remove(it) }
        }
        _albumSubdirsVersion.update { it + 1L }
        _cachedVisibleMediaItems.update { map ->
            map.filterKeys { LanGalleryIds.parseRegistrationFolderId(it) != folderId }
        }
        ExplorerMediaGalleryBridge.evictSessionsMatchingPrefix("gallery:$LAN_BUCKET_PREFIX$folderId")
    }

    private fun persistUnlockedSnapshot(
        regs: List<IncludedNetworkGalleryFolderEntity>,
        liveMap: Map<String, List<LanGalleryAlbumSummary>>
    ) {
        synchronized(snapshotCache) {
            val currentRegs = latestRegistrations
            val currentLiveMap = _liveAlbumsByFolderId.value
            val unlockedAlbums = ArrayList<LanGalleryAlbumSummary>()
            for (reg in currentRegs) {
                if (reg.tieToHiddenToggle) continue
                val summaries = currentLiveMap[reg.folderId].takeUnless { it.isNullOrEmpty() }
                    ?: decodeOrSynthesizeCachedAlbums(reg)
                unlockedAlbums.addAll(summaries.filterNot { it.tieToHiddenToggle })
            }
            snapshotCache.writeUnlockedSnapshot(unlockedAlbums)
        }
    }

    private fun decodeOrSynthesizeCachedAlbums(reg: IncludedNetworkGalleryFolderEntity): List<LanGalleryAlbumSummary> =
        LanGalleryMappers.decodeOrSynthesizeCachedAlbums(
            reg = reg,
            isOffline = reg.folderId in _offlineFolderIds.value,
            hasSyncError = reg.folderId in _syncErrorFolderIds.value
        )

    private data class AlbumLoadTrigger(
        val reg: IncludedNetworkGalleryFolderEntity?,
        val settings: AppSettings,
        val privacyUnlocked: Boolean
    )

    companion object {
        private const val MAX_CACHED_ALBUM_LISTINGS = 16
    }
}
