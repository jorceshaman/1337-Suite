package com.danielsapps.suite1337.ui.remote.immich

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichAlbum
import com.danielsapps.suite1337.core.remote.immich.ImmichApiClient
import com.danielsapps.suite1337.core.remote.immich.ImmichAsset
import com.danielsapps.suite1337.core.remote.immich.ImmichBulkCheckItem
import com.danielsapps.suite1337.core.remote.immich.ImmichCoilCacheHygiene
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.immich.ImmichSearchFilter
import com.danielsapps.suite1337.core.remote.immich.ImmichSha1Hasher
import com.danielsapps.suite1337.core.remote.immich.ImmichTimeBucket
import com.danielsapps.suite1337.core.remote.immich.ImmichVideoStreamConfig
import com.danielsapps.suite1337.core.remote.immich.ImmichWorkingCacheManager
import com.danielsapps.suite1337.core.remote.network.EndpointResolutionSnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaSnapshot
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ImmichBrowserTab(val title: String) {
    TIMELINE("Timeline"),
    ALBUMS("Albums"),
    FAVORITES("Favorites"),
    SEARCH("Search & EXIF")
}

enum class ImmichEditorTarget(val label: String) {
    MEDIA_STUDIO("Unified Media Studio"),
    LAYER_PHOTO_STUDIO("Layer Photo Studio"),
    BATCH_IMAGE_STUDIO("Batch Image Studio"),
    AI_ENHANCER_STUDIO("AI Image Enhancer"),
    IOPAINT_STUDIO("IOPaint Studio"),
    VISION_AI_STUDIO("Vision & BYOK AI"),
    WORKFLOW_BUILDER("Workflow Builder"),
    INSPECTOR("Media & EXIF Inspector"),
    LOCAL_AI_BG_REMOVER("Local AI: Cutout"),
    LOCAL_AI_MAGIC_ERASER("Local AI: Magic Eraser"),
    LOCAL_AI_UPSCALER_FACE("Local AI: Upscale & Face"),
    LOCAL_AI_OCR("Local AI: Offline OCR"),
    LOCAL_AI_AUTO_TAGGER("Local AI: Auto-Tag")
}

sealed interface ImmichBrowserEvent {
    data class OpenEditor(
        val uri: Uri,
        val asset: ImmichAsset,
        val target: ImmichEditorTarget
    ) : ImmichBrowserEvent

    data class ShowMessage(val message: UiText) : ImmichBrowserEvent
}

data class ImmichBrowserUiState(
    val selectedTab: ImmichBrowserTab = ImmichBrowserTab.TIMELINE,
    val isEnabled: Boolean = false,
    val isConfigured: Boolean = false,
    val hasTier1Configured: Boolean = false,
    val endpointSnapshot: EndpointResolutionSnapshot = EndpointResolutionSnapshot(RemoteServiceId.IMMICH),
    val quotaSnapshot: ServiceQuotaSnapshot? = null,
    val autoUploadExportsToImmich: Boolean = false,
    val autoUploadAlbumName: String = "",
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isCheckingUploads: Boolean = false,
    val errorMessage: UiText? = null,
    val buckets: List<ImmichTimeBucket> = emptyList(),
    val bucketAssets: Map<String, List<ImmichAsset>> = emptyMap(),
    val loadingBuckets: Set<String> = emptySet(),
    val expandedBuckets: Set<String> = emptySet(),
    val albums: List<ImmichAlbum> = emptyList(),
    val openedAlbum: ImmichAlbum? = null,
    val openedAlbumAssets: List<ImmichAsset> = emptyList(),
    val favorites: List<ImmichAsset> = emptyList(),
    val searchFilter: ImmichSearchFilter = ImmichSearchFilter(),
    val searchResults: List<ImmichAsset> = emptyList(),
    val hasSearched: Boolean = false,
    val selectedAssetIds: Set<String> = emptySet(),
    val inspectedAsset: ImmichAsset? = null,
    val inspectedStreamConfig: ImmichVideoStreamConfig? = null,
    val isLoadingVideoStream: Boolean = false,
    val stagingEditorAssetId: String? = null,
    val stagingProgressPercent: Int = 0,
    val stagingMessage: UiText? = null,
    val activeImmichTransferCount: Int = 0,
    val recentImmichTransfers: List<RemoteTransferEntity> = emptyList()
) {
    val canConnect: Boolean
        get() = isEnabled && isConfigured

    val isSelectionMode: Boolean
        get() = selectedAssetIds.isNotEmpty()
}

private data class ImmichContentState(
    val selectedTab: ImmichBrowserTab = ImmichBrowserTab.TIMELINE,
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isCheckingUploads: Boolean = false,
    val errorMessage: UiText? = null,
    val buckets: List<ImmichTimeBucket> = emptyList(),
    val bucketAssets: Map<String, List<ImmichAsset>> = emptyMap(),
    val loadingBuckets: Set<String> = emptySet(),
    val expandedBuckets: Set<String> = emptySet(),
    val albums: List<ImmichAlbum> = emptyList(),
    val openedAlbum: ImmichAlbum? = null,
    val openedAlbumAssets: List<ImmichAsset> = emptyList(),
    val favorites: List<ImmichAsset> = emptyList(),
    val searchFilter: ImmichSearchFilter = ImmichSearchFilter(),
    val searchResults: List<ImmichAsset> = emptyList(),
    val hasSearched: Boolean = false,
    val selectedAssetIds: Set<String> = emptySet(),
    val inspectedAsset: ImmichAsset? = null,
    val inspectedStreamConfig: ImmichVideoStreamConfig? = null,
    val isLoadingVideoStream: Boolean = false,
    val stagingEditorAssetId: String? = null,
    val stagingProgressPercent: Int = 0,
    val stagingMessage: UiText? = null
)

class ImmichBrowserViewModel(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val networkChangeMonitor: NetworkChangeMonitor,
    private val serviceQuotaMonitor: ServiceQuotaMonitor,
    private val immichApiClient: ImmichApiClient,
    private val immichMedia3StreamFactory: ImmichMedia3StreamFactory,
    private val immichWorkingCacheManager: ImmichWorkingCacheManager,
    private val remoteTransferQueue: RemoteTransferQueue,
    private val scopedMediaStorage: ScopedMediaStorage,
    private val exportDestinationManager: ExportDestinationManager,
    settingsPreferences: AppSettingsPreferences,
    private val imageLoader: ImageLoader
) : ViewModel() {

    private val contentState = MutableStateFlow(ImmichContentState())
    private val _events = MutableSharedFlow<ImmichBrowserEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<ImmichBrowserEvent> = _events.asSharedFlow()

    val uiState: StateFlow<ImmichBrowserUiState> = combine(
        contentState,
        serverConfigRepository.configsFlow,
        endpointResolver.statesFlow,
        serviceQuotaMonitor.quotas,
        settingsPreferences.settingsFlow,
        remoteTransferQueue.activeQueueFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val content = values[0] as ImmichContentState
        @Suppress("UNCHECKED_CAST")
        val configs = values[1] as Map<RemoteServiceId, RemoteServiceConfig>
        @Suppress("UNCHECKED_CAST")
        val endpoints = values[2] as Map<RemoteServiceId, EndpointResolutionSnapshot>
        @Suppress("UNCHECKED_CAST")
        val quotas = values[3] as List<ServiceQuotaSnapshot>
        val settings = values[4] as AppSettings
        @Suppress("UNCHECKED_CAST")
        val activeTransfers = values[5] as List<RemoteTransferEntity>

        val cfg = configs[RemoteServiceId.IMMICH] ?: RemoteServiceConfig(RemoteServiceId.IMMICH)
        val endpoint = endpoints[RemoteServiceId.IMMICH] ?: EndpointResolutionSnapshot(RemoteServiceId.IMMICH)
        val quota = quotas.firstOrNull { it.serviceId == RemoteServiceId.IMMICH }
        val immichTransfers = activeTransfers.filter { it.serviceId == RemoteServiceId.IMMICH.id }
        val autoUploadToImmich = settings.autoUploadExportsEnabled &&
            (settings.autoUploadTargetServiceId == null ||
                settings.autoUploadTargetServiceId.equals(RemoteServiceId.IMMICH.id, ignoreCase = true))

        ImmichBrowserUiState(
            selectedTab = content.selectedTab,
            isEnabled = cfg.isEnabled,
            isConfigured = cfg.hasSavedCredentials,
            hasTier1Configured = cfg.hasTier1Endpoint,
            endpointSnapshot = endpoint,
            quotaSnapshot = quota,
            autoUploadExportsToImmich = autoUploadToImmich,
            autoUploadAlbumName = settings.autoUploadRemotePath,
            isLoading = content.isLoading,
            isRefreshing = content.isRefreshing,
            isCheckingUploads = content.isCheckingUploads,
            errorMessage = content.errorMessage,
            buckets = content.buckets,
            bucketAssets = content.bucketAssets,
            loadingBuckets = content.loadingBuckets,
            expandedBuckets = content.expandedBuckets,
            albums = content.albums,
            openedAlbum = content.openedAlbum,
            openedAlbumAssets = content.openedAlbumAssets,
            favorites = content.favorites,
            searchFilter = content.searchFilter,
            searchResults = content.searchResults,
            hasSearched = content.hasSearched,
            selectedAssetIds = content.selectedAssetIds,
            inspectedAsset = content.inspectedAsset,
            inspectedStreamConfig = content.inspectedStreamConfig,
            isLoadingVideoStream = content.isLoadingVideoStream,
            stagingEditorAssetId = content.stagingEditorAssetId,
            stagingProgressPercent = content.stagingProgressPercent,
            stagingMessage = content.stagingMessage,
            activeImmichTransferCount = immichTransfers.size,
            recentImmichTransfers = immichTransfers
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ImmichBrowserUiState()
    )

    init {
        viewModelScope.launch {
            val cfg = serverConfigRepository.getConfig(RemoteServiceId.IMMICH)
            if (cfg.isEnabled && cfg.hasSavedCredentials) {
                refreshAll()
            }
        }
    }

    fun selectTab(tab: ImmichBrowserTab) {
        contentState.update { it.copy(selectedTab = tab) }
        val state = uiState.value
        if (!state.canConnect) return
        when (tab) {
            ImmichBrowserTab.TIMELINE -> if (state.buckets.isEmpty() && !state.isLoading) refreshTimeline()
            ImmichBrowserTab.ALBUMS -> if (state.albums.isEmpty() && !state.isLoading) loadAlbums()
            ImmichBrowserTab.FAVORITES -> if (state.favorites.isEmpty() && !state.isLoading) loadFavorites()
            ImmichBrowserTab.SEARCH -> Unit
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            val cfg = serverConfigRepository.getConfig(RemoteServiceId.IMMICH)
            if (!cfg.isEnabled || !cfg.hasSavedCredentials) {
                contentState.update { it.copy(isLoading = false, isRefreshing = false, errorMessage = null) }
                return@launch
            }
            contentState.update { it.copy(isRefreshing = true, errorMessage = null) }
            runCatching {
                endpointResolver.resolve(RemoteServiceId.IMMICH, cfg)
                immichApiClient.fetchAndPublishQuota()
                when (contentState.value.selectedTab) {
                    ImmichBrowserTab.TIMELINE -> refreshTimelineInternal()
                    ImmichBrowserTab.ALBUMS -> loadAlbumsInternal()
                    ImmichBrowserTab.FAVORITES -> loadFavoritesInternal()
                    ImmichBrowserTab.SEARCH -> if (contentState.value.hasSearched) executeSearchInternal() else refreshTimelineInternal()
                }
            }.onFailure { err ->
                contentState.update {
                    it.copy(errorMessage = UserFriendlyErrorMapper.map(err))
                }
            }
            contentState.update { it.copy(isRefreshing = false, isLoading = false) }
        }
    }

    fun retryConnectionNow() {
        viewModelScope.launch {
            contentState.update { it.copy(isRefreshing = true, errorMessage = null) }
            val result = networkChangeMonitor.retryNow(RemoteServiceId.IMMICH)
            if (result.state.isReachable) {
                runCatching {
                    immichApiClient.fetchAndPublishQuota()
                    refreshTimelineInternal()
                }.onFailure { err ->
                    contentState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
            } else {
                contentState.update {
                    it.copy(
                        errorMessage = result.statusMessage?.let { msg -> UiText.DynamicString(msg) }
                            ?: UiText.StringResource(R.string.error_network_connect)
                    )
                }
            }
            contentState.update { it.copy(isRefreshing = false) }
        }
    }

    fun recheckLocalTier1Now() {
        viewModelScope.launch {
            contentState.update { it.copy(isRefreshing = true) }
            val result = networkChangeMonitor.recheckLocalIpNow(RemoteServiceId.IMMICH)
            if (result.state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UiText.StringResource(R.string.immich_vm_upgraded_local_wifi)))
                runCatching { immichApiClient.fetchAndPublishQuota() }
            } else {
                val routeLabel = when (result.state) {
                    TwoTierConnectionState.CONNECTING -> UiText.StringResource(R.string.connection_state_connecting)
                    TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> UiText.StringResource(R.string.connection_state_local)
                    TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> UiText.StringResource(R.string.connection_state_remote)
                    TwoTierConnectionState.UNREACHABLE -> UiText.StringResource(R.string.connection_state_unreachable)
                }
                _events.tryEmit(
                    ImmichBrowserEvent.ShowMessage(UiText.StringResource(R.string.immich_vm_staying_route, routeLabel))
                )
            }
            contentState.update { it.copy(isRefreshing = false) }
        }
    }

    fun refreshTimeline() {
        viewModelScope.launch {
            contentState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching {
                refreshTimelineInternal()
                immichApiClient.fetchAndPublishQuota()
            }.onFailure { err ->
                contentState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
            }
            contentState.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun refreshTimelineInternal() {
        val buckets = immichApiClient.listTimeBuckets()
        val initialExpanded = contentState.value.expandedBuckets.ifEmpty {
            buckets.take(2).map { it.timeBucket }.toSet()
        }
        contentState.update {
            it.copy(
                buckets = buckets,
                expandedBuckets = initialExpanded
            )
        }
        for (bucketKey in initialExpanded.take(3)) {
            if (bucketKey in buckets.map { it.timeBucket }) {
                loadBucketAssetsInternal(bucketKey)
            }
        }
    }

    fun toggleBucketExpanded(timeBucket: String) {
        val current = contentState.value.expandedBuckets
        val willExpand = timeBucket !in current
        contentState.update {
            it.copy(
                expandedBuckets = if (willExpand) current + timeBucket else current - timeBucket
            )
        }
        if (willExpand && contentState.value.bucketAssets[timeBucket] == null) {
            loadBucketAssets(timeBucket)
        }
    }

    fun loadBucketAssets(timeBucket: String) {
        viewModelScope.launch {
            loadBucketAssetsInternal(timeBucket)
        }
    }

    private suspend fun loadBucketAssetsInternal(timeBucket: String) {
        contentState.update { it.copy(loadingBuckets = it.loadingBuckets + timeBucket) }
        runCatching {
            immichApiClient.getTimeBucketAssets(timeBucket)
        }.onSuccess { assets ->
            contentState.update { cur ->
                val nextBuckets = LinkedHashMap<String, List<ImmichAsset>>(cur.bucketAssets.size + 1)
                cur.bucketAssets.forEach { (k, v) ->
                    if (k != timeBucket) nextBuckets[k] = v
                }
                nextBuckets[timeBucket] = assets
                while (nextBuckets.size > MAX_CACHED_TIMELINE_BUCKETS) {
                    val oldestKey = nextBuckets.keys.firstOrNull { it != timeBucket && it !in cur.expandedBuckets }
                        ?: nextBuckets.keys.firstOrNull { it != timeBucket }
                        ?: break
                    nextBuckets.remove(oldestKey)
                }
                cur.copy(
                    bucketAssets = nextBuckets,
                    loadingBuckets = cur.loadingBuckets - timeBucket
                )
            }
        }.onFailure { err ->
            contentState.update {
                it.copy(
                    loadingBuckets = it.loadingBuckets - timeBucket,
                    errorMessage = UserFriendlyErrorMapper.map(err)
                )
            }
        }
    }

    fun loadAlbums() {
        viewModelScope.launch {
            contentState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { loadAlbumsInternal() }
                .onFailure { err ->
                    contentState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
            contentState.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun loadAlbumsInternal() {
        val albums = immichApiClient.listAlbums(includeShared = true)
        contentState.update { it.copy(albums = albums) }
    }

    fun openAlbum(album: ImmichAlbum) {
        viewModelScope.launch {
            contentState.update {
                it.copy(
                    openedAlbum = album,
                    openedAlbumAssets = emptyList(),
                    isLoading = true,
                    errorMessage = null
                )
            }
            runCatching {
                immichApiClient.getAlbumAssets(album.id)
            }.onSuccess { (freshAlbum, assets) ->
                contentState.update {
                    it.copy(
                        openedAlbum = freshAlbum,
                        openedAlbumAssets = assets,
                        isLoading = false
                    )
                }
            }.onFailure { err ->
                contentState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = UserFriendlyErrorMapper.map(err)
                    )
                }
            }
        }
    }

    fun closeAlbum() {
        contentState.update { it.copy(openedAlbum = null, openedAlbumAssets = emptyList()) }
    }

    fun createAlbum(albumName: String, description: String = "") {
        val clean = albumName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                immichApiClient.createAlbum(clean, description)
            }.onSuccess { created ->
                contentState.update { it.copy(albums = listOf(created) + it.albums) }
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UiText.StringResource(R.string.immich_vm_album_created, created.albumName)))
            }.onFailure { err ->
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
            }
        }
    }

    fun addSelectedToAlbum(albumId: String) {
        val ids = contentState.value.selectedAssetIds.toList()
        if (ids.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                immichApiClient.addAssetsToAlbum(albumId, ids)
            }.onSuccess {
                clearSelection()
                loadAlbums()
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UiText.PluralResource(R.plurals.immich_vm_added_to_album, ids.size)))
            }.onFailure { err ->
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
            }
        }
    }

    fun loadFavorites() {
        viewModelScope.launch {
            contentState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { loadFavoritesInternal() }
                .onFailure { err ->
                    contentState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
            contentState.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun loadFavoritesInternal() {
        val favs = immichApiClient.listFavorites()
        contentState.update { it.copy(favorites = favs) }
    }

    fun toggleFavorite(asset: ImmichAsset) {
        val nextFav = !asset.isFavorite
        viewModelScope.launch {
            applyFavoriteStateLocally(asset.id, nextFav)
            runCatching {
                immichApiClient.setAssetFavorite(asset.id, nextFav)
            }.onSuccess {
                _events.tryEmit(
                    ImmichBrowserEvent.ShowMessage(
                        UiText.StringResource(if (nextFav) R.string.immich_vm_fav_added else R.string.immich_vm_fav_removed)
                    )
                )
            }.onFailure { err ->
                applyFavoriteStateLocally(asset.id, !nextFav)
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
            }
        }
    }

    fun setSelectedFavorites(favorite: Boolean) {
        val selected = resolveSelectedAssets()
        if (selected.isEmpty()) return
        viewModelScope.launch {
            selected.forEach { asset ->
                applyFavoriteStateLocally(asset.id, favorite)
                runCatching { immichApiClient.setAssetFavorite(asset.id, favorite) }
            }
            clearSelection()
            _events.tryEmit(
                ImmichBrowserEvent.ShowMessage(
                    UiText.PluralResource(
                        if (favorite) R.plurals.immich_vm_favorited_count else R.plurals.immich_vm_unfavorited_count,
                        selected.size
                    )
                )
            )
        }
    }

    fun updateSearchFilter(transform: (ImmichSearchFilter) -> ImmichSearchFilter) {
        contentState.update { it.copy(searchFilter = transform(it.searchFilter)) }
    }

    fun clearSearchFilters() {
        contentState.update {
            it.copy(
                searchFilter = ImmichSearchFilter(),
                searchResults = emptyList(),
                hasSearched = false
            )
        }
    }

    fun executeSearch() {
        viewModelScope.launch {
            contentState.update { it.copy(isLoading = true, errorMessage = null) }
            runCatching { executeSearchInternal() }
                .onFailure { err ->
                    contentState.update { it.copy(errorMessage = UserFriendlyErrorMapper.map(err)) }
                }
            contentState.update { it.copy(isLoading = false) }
        }
    }

    private suspend fun executeSearchInternal() {
        val results = immichApiClient.searchAssets(contentState.value.searchFilter)
        contentState.update { it.copy(searchResults = results, hasSearched = true) }
    }

    fun toggleSelection(assetId: String) {
        contentState.update { state ->
            val updated = if (assetId in state.selectedAssetIds) {
                state.selectedAssetIds - assetId
            } else {
                state.selectedAssetIds + assetId
            }
            state.copy(selectedAssetIds = updated)
        }
    }

    fun selectAllVisible() {
        val visible = currentVisibleAssets().map { it.id }.toSet()
        contentState.update { it.copy(selectedAssetIds = visible) }
    }

    fun clearSelection() {
        contentState.update { it.copy(selectedAssetIds = emptySet()) }
    }

    fun openAssetPreview(asset: ImmichAsset) {
        contentState.update {
            it.copy(
                inspectedAsset = asset,
                inspectedStreamConfig = null,
                isLoadingVideoStream = asset.isVideo
            )
        }
        viewModelScope.launch {
            runCatching { immichApiClient.getAssetDetails(asset.id) }.getOrNull()?.let { detailed ->
                contentState.update { state ->
                    if (state.inspectedAsset?.id == detailed.id) {
                        state.copy(inspectedAsset = detailed)
                    } else {
                        state
                    }
                }
            }
            if (asset.isVideo) {
                runCatching {
                    immichMedia3StreamFactory.resolveVideoStreamConfig(asset.id)
                }.onSuccess { streamCfg ->
                    contentState.update { state ->
                        if (state.inspectedAsset?.id == asset.id) {
                            state.copy(inspectedStreamConfig = streamCfg, isLoadingVideoStream = false)
                        } else {
                            state
                        }
                    }
                }.onFailure { err ->
                    contentState.update { it.copy(isLoadingVideoStream = false) }
                    _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
                }
            }
        }
    }

    fun closeAssetPreview() {
        contentState.update {
            it.copy(
                inspectedAsset = null,
                inspectedStreamConfig = null,
                isLoadingVideoStream = false
            )
        }
    }

    /**
     * Pre-checks SHA-1 hashes against `/api/assets/bulk-upload-check` before queuing non-duplicate
     * files (smallest-first) into [RemoteTransferQueue].
     */
    fun uploadLocalUris(uris: List<Uri>, targetAlbum: ImmichAlbum? = contentState.value.openedAlbum) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            contentState.update { it.copy(isCheckingUploads = true, errorMessage = null) }
            try {
                val prepared = withContext(Dispatchers.IO) {
                    uris.mapNotNull { uri ->
                        scopedMediaStorage.tryTakePersistableReadPermission(uri)
                        val name = scopedMediaStorage.resolveDisplayName(uri)
                        val mime = scopedMediaStorage.resolveExtension(uri).let { ext ->
                            com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.guessMimeType("file.$ext", false)
                        }
                        val (sha1, countedBytes) = scopedMediaStorage.openInputStream(uri)?.use { stream ->
                            ImmichSha1Hasher.computeSha1Hex(stream)
                        } ?: return@mapNotNull null
                        val size = scopedMediaStorage.resolveFileSizeBytes(uri)?.takeIf { it > 0L } ?: countedBytes
                        val localId = "upload_${sha1.take(12)}_$size"
                        PreparedUpload(
                            uri = uri,
                            localId = localId,
                            displayName = name,
                            mimeType = mime,
                            sizeBytes = size,
                            sha1Hex = sha1
                        )
                    }.sortedBy { it.sizeBytes }
                }

                if (prepared.isEmpty()) {
                    _events.tryEmit(ImmichBrowserEvent.ShowMessage(UiText.StringResource(R.string.immich_vm_no_readable_uploads)))
                    return@launch
                }

                val dupResults = immichApiClient.checkBulkDuplicates(
                    prepared.map { ImmichBulkCheckItem(it.localId, it.sha1Hex) }
                ).associateBy { it.localId }

                val duplicateAssetIds = mutableListOf<String>()
                var queuedCount = 0
                var deferredCount = 0
                var waitingWifiCount = 0
                var rejectedCount = 0

                for (item in prepared) {
                    val check = dupResults[item.localId]
                    if (check?.isDuplicate == true) {
                        check.existingAssetId?.let { duplicateAssetIds += it }
                        continue
                    }
                    val remoteTarget = targetAlbum?.albumName?.let { "$it/${item.displayName}" } ?: item.displayName
                    val outcome = remoteTransferQueue.enqueueTransfer(
                        RemoteTransferRequest(
                            serviceId = RemoteServiceId.IMMICH,
                            direction = RemoteTransferDirection.UPLOAD,
                            title = item.displayName,
                            localUriOrPath = item.uri.toString(),
                            remotePath = remoteTarget,
                            mimeType = item.mimeType,
                            totalBytes = item.sizeBytes,
                            sha1Hex = item.sha1Hex
                        )
                    )
                    when (outcome) {
                        is TransferEnqueueOutcome.Enqueued -> {
                            queuedCount++
                            if (outcome.deferredForTier1) deferredCount++
                            if (outcome.waitingForWifi) waitingWifiCount++
                        }
                        is TransferEnqueueOutcome.Rejected -> rejectedCount++
                    }
                }

                if (targetAlbum != null && duplicateAssetIds.isNotEmpty()) {
                    runCatching { immichApiClient.addAssetsToAlbum(targetAlbum.id, duplicateAssetIds) }
                }

                val summaryParts = buildList<UiText> {
                    if (queuedCount > 0) add(UiText.PluralResource(R.plurals.immich_vm_queued_uploads, queuedCount))
                    if (duplicateAssetIds.isNotEmpty()) add(UiText.PluralResource(R.plurals.immich_vm_skipped_duplicates, duplicateAssetIds.size))
                    if (deferredCount > 0) add(UiText.PluralResource(R.plurals.immich_vm_waiting_local_wifi_count, deferredCount))
                    if (waitingWifiCount > 0) add(UiText.PluralResource(R.plurals.immich_vm_waiting_wifi_count, waitingWifiCount))
                    if (rejectedCount > 0) add(UiText.PluralResource(R.plurals.immich_vm_rejected_quota_count, rejectedCount))
                }
                val summary = if (summaryParts.isEmpty()) {
                    UiText.StringResource(R.string.immich_vm_nothing_queued)
                } else {
                    summaryParts.reduce { acc, next ->
                        UiText.StringResource(R.string.sync_card_mode_remote, acc, next)
                    }
                }

                _events.tryEmit(ImmichBrowserEvent.ShowMessage(summary))
            } catch (t: Throwable) {
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(t)))
            } finally {
                contentState.update { it.copy(isCheckingUploads = false) }
            }
        }
    }

    fun downloadSelectedAssets() {
        val selected = resolveSelectedAssets()
        if (selected.isEmpty()) return
        downloadAssets(selected)
        clearSelection()
    }

    fun downloadSingleAsset(asset: ImmichAsset) {
        downloadAssets(listOf(asset))
    }

    private fun downloadAssets(assets: List<ImmichAsset>) {
        viewModelScope.launch {
            var queued = 0
            var waitingWifi = 0
            var rejected = 0
            for (asset in assets.sortedBy { it.fileSizeBytes }) {
                val resolved = if (asset.fileSizeBytes <= 0L) {
                    runCatching { immichApiClient.getAssetDetails(asset.id) }.getOrNull() ?: asset
                } else {
                    asset
                }
                val outcome = remoteTransferQueue.enqueueTransfer(
                    RemoteTransferRequest(
                        serviceId = RemoteServiceId.IMMICH,
                        direction = RemoteTransferDirection.DOWNLOAD,
                        title = resolved.originalFileName,
                        localUriOrPath = resolved.originalFileName,
                        remotePath = resolved.id,
                        mimeType = resolved.mimeType,
                        totalBytes = resolved.fileSizeBytes,
                        sha1Hex = resolved.checksum
                    )
                )
                when (outcome) {
                    is TransferEnqueueOutcome.Enqueued -> {
                        queued++
                        if (outcome.waitingForWifi) waitingWifi++
                    }
                    is TransferEnqueueOutcome.Rejected -> rejected++
                }
            }
            val msgParts = buildList<UiText> {
                if (queued > 0) add(UiText.PluralResource(R.plurals.immich_vm_queued_downloads, queued))
                if (waitingWifi > 0) add(UiText.PluralResource(R.plurals.immich_vm_waiting_wifi_count, waitingWifi))
                if (rejected > 0) add(UiText.PluralResource(R.plurals.immich_vm_blocked_space_count, rejected))
            }
            val msg = if (msgParts.isEmpty()) {
                UiText.StringResource(R.string.immich_vm_nothing_downloaded)
            } else {
                msgParts.reduce { acc, next ->
                    UiText.StringResource(R.string.sync_card_mode_remote, acc, next)
                }
            }
            _events.tryEmit(ImmichBrowserEvent.ShowMessage(msg))
        }
    }

    fun deleteSelectedAssets(permanent: Boolean = false) {
        val selected = resolveSelectedAssets()
        if (selected.isEmpty()) return
        val ids = selected.map { it.id }
        viewModelScope.launch {
            runCatching {
                immichApiClient.deleteAssets(ids, forcePermanent = permanent)
            }.onSuccess {
                ids.forEach { ImmichCoilCacheHygiene.evictAsset(imageLoader, it) }
                removeAssetsLocally(ids.toSet())
                clearSelection()
                runCatching { immichApiClient.fetchAndPublishQuota() }
                _events.tryEmit(
                    ImmichBrowserEvent.ShowMessage(
                        UiText.PluralResource(
                            if (permanent) R.plurals.immich_vm_deleted_perm else R.plurals.immich_vm_trashed_count,
                            ids.size
                        )
                    )
                )
            }.onFailure { err ->
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(err)))
            }
        }
    }

    fun setAutoUploadFinishedExportsToImmich(enabled: Boolean, albumName: String? = null) {
        viewModelScope.launch {
            exportDestinationManager.setAutoUploadToImmich(enabled, albumName)
        }
    }

    /**
     * Downloads the full-resolution original Immich asset into `cacheDir/immich_working_cache/`
     * and navigates directly into the requested Suite 1337 editor (**Media Studio**, **Layer
     * Photo Studio**, **Batch Image Studio**, or **Local AI Studio**).
     */
    fun prepareAssetForEditor(asset: ImmichAsset, target: ImmichEditorTarget) {
        if (contentState.value.stagingEditorAssetId != null) return
        viewModelScope.launch {
            contentState.update {
                it.copy(
                    stagingEditorAssetId = asset.id,
                    stagingProgressPercent = 0,
                    stagingMessage = UiText.StringResource(
                        R.string.immich_vm_staging_for,
                        UiText.StringResource(targetLabelRes(target))
                    )
                )
            }
            try {
                val cachedUri = immichWorkingCacheManager.stageOriginalForEditing(
                    asset = asset,
                    onProgress = { read, total ->
                        val pct = if (total > 0L) ((read * 100L) / total).toInt().coerceIn(0, 100) else 0
                        contentState.update {
                            it.copy(
                                stagingProgressPercent = pct,
                                stagingMessage = if (total > 0L) {
                                    UiText.StringResource(R.string.immich_vm_staging_pct, pct)
                                } else {
                                    UiText.StringResource(R.string.immich_vm_staging)
                                }
                            )
                        }
                    }
                )
                contentState.update {
                    it.copy(
                        inspectedAsset = null,
                        inspectedStreamConfig = null,
                        stagingEditorAssetId = null,
                        stagingProgressPercent = 0,
                        stagingMessage = null
                    )
                }
                _events.emit(ImmichBrowserEvent.OpenEditor(cachedUri, asset, target))
            } catch (t: Throwable) {
                contentState.update {
                    it.copy(
                        stagingEditorAssetId = null,
                        stagingProgressPercent = 0,
                        stagingMessage = null
                    )
                }
                _events.tryEmit(ImmichBrowserEvent.ShowMessage(UserFriendlyErrorMapper.map(t)))
            }
        }
    }

    private fun targetLabelRes(target: ImmichEditorTarget): Int = when (target) {
        ImmichEditorTarget.MEDIA_STUDIO -> R.string.immich_editor_media_studio
        ImmichEditorTarget.LAYER_PHOTO_STUDIO -> R.string.immich_editor_layer_photo
        ImmichEditorTarget.BATCH_IMAGE_STUDIO -> R.string.immich_editor_batch_image
        ImmichEditorTarget.AI_ENHANCER_STUDIO -> R.string.immich_editor_ai_enhancer
        ImmichEditorTarget.IOPAINT_STUDIO -> R.string.immich_editor_iopaint
        ImmichEditorTarget.VISION_AI_STUDIO -> R.string.immich_editor_vision_ai
        ImmichEditorTarget.WORKFLOW_BUILDER -> R.string.immich_editor_workflow
        ImmichEditorTarget.INSPECTOR -> R.string.immich_editor_inspector
        ImmichEditorTarget.LOCAL_AI_BG_REMOVER -> R.string.immich_editor_local_bg_remover
        ImmichEditorTarget.LOCAL_AI_MAGIC_ERASER -> R.string.immich_editor_local_magic_eraser
        ImmichEditorTarget.LOCAL_AI_UPSCALER_FACE -> R.string.immich_editor_local_upscale_face
        ImmichEditorTarget.LOCAL_AI_OCR -> R.string.immich_editor_local_ocr
        ImmichEditorTarget.LOCAL_AI_AUTO_TAGGER -> R.string.immich_editor_local_auto_tagger
    }

    private fun applyFavoriteStateLocally(assetId: String, favorite: Boolean) {
        contentState.update { state ->
            val updatedBuckets = state.bucketAssets.mapValues { (_, list) ->
                list.map { if (it.id == assetId) it.copy(isFavorite = favorite) else it }
            }
            val updatedAlbumAssets = state.openedAlbumAssets.map {
                if (it.id == assetId) it.copy(isFavorite = favorite) else it
            }
            val updatedSearch = state.searchResults.map {
                if (it.id == assetId) it.copy(isFavorite = favorite) else it
            }
            val updatedFavs = if (favorite) {
                val match = (updatedBuckets.values.flatten() + updatedAlbumAssets + updatedSearch)
                    .firstOrNull { it.id == assetId }
                if (match != null && state.favorites.none { it.id == assetId }) {
                    listOf(match) + state.favorites
                } else {
                    state.favorites.map { if (it.id == assetId) it.copy(isFavorite = true) else it }
                }
            } else {
                state.favorites.filterNot { it.id == assetId }
            }
            val updatedInspected = state.inspectedAsset?.let {
                if (it.id == assetId) it.copy(isFavorite = favorite) else it
            }
            state.copy(
                bucketAssets = updatedBuckets,
                openedAlbumAssets = updatedAlbumAssets,
                favorites = updatedFavs,
                searchResults = updatedSearch,
                inspectedAsset = updatedInspected
            )
        }
    }

    private fun removeAssetsLocally(ids: Set<String>) {
        contentState.update { state ->
            state.copy(
                bucketAssets = state.bucketAssets.mapValues { (_, list) -> list.filterNot { it.id in ids } },
                openedAlbumAssets = state.openedAlbumAssets.filterNot { it.id in ids },
                favorites = state.favorites.filterNot { it.id in ids },
                searchResults = state.searchResults.filterNot { it.id in ids },
                inspectedAsset = state.inspectedAsset?.takeUnless { it.id in ids }
            )
        }
    }

    private fun currentVisibleAssets(): List<ImmichAsset> {
        val s = contentState.value
        return when (s.selectedTab) {
            ImmichBrowserTab.TIMELINE -> s.expandedBuckets.flatMap { s.bucketAssets[it].orEmpty() }
            ImmichBrowserTab.ALBUMS -> s.openedAlbumAssets
            ImmichBrowserTab.FAVORITES -> s.favorites
            ImmichBrowserTab.SEARCH -> s.searchResults
        }
    }

    private fun resolveSelectedAssets(): List<ImmichAsset> {
        val ids = contentState.value.selectedAssetIds
        if (ids.isEmpty()) return emptyList()
        val s = contentState.value
        val all = LinkedHashMap<String, ImmichAsset>()
        s.bucketAssets.values.flatten().forEach { all[it.id] = it }
        s.openedAlbumAssets.forEach { all[it.id] = it }
        s.favorites.forEach { all[it.id] = it }
        s.searchResults.forEach { all[it.id] = it }
        return ids.mapNotNull { all[it] }
    }

    private data class PreparedUpload(
        val uri: Uri,
        val localId: String,
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val sha1Hex: String
    )

    override fun onCleared() {
        contentState.update {
            it.copy(
                bucketAssets = emptyMap(),
                openedAlbumAssets = emptyList(),
                favorites = emptyList(),
                searchResults = emptyList()
            )
        }
        super.onCleared()
    }

    companion object {
        private const val MAX_CACHED_TIMELINE_BUCKETS = 12
        fun factory(
            serverConfigRepository: ServerConfigRepository,
            endpointResolver: TwoTierEndpointResolver,
            networkChangeMonitor: NetworkChangeMonitor,
            serviceQuotaMonitor: ServiceQuotaMonitor,
            immichApiClient: ImmichApiClient,
            immichMedia3StreamFactory: ImmichMedia3StreamFactory,
            immichWorkingCacheManager: ImmichWorkingCacheManager,
            remoteTransferQueue: RemoteTransferQueue,
            scopedMediaStorage: ScopedMediaStorage,
            exportDestinationManager: ExportDestinationManager,
            settingsPreferences: AppSettingsPreferences,
            imageLoader: ImageLoader
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return ImmichBrowserViewModel(
                    serverConfigRepository = serverConfigRepository,
                    endpointResolver = endpointResolver,
                    networkChangeMonitor = networkChangeMonitor,
                    serviceQuotaMonitor = serviceQuotaMonitor,
                    immichApiClient = immichApiClient,
                    immichMedia3StreamFactory = immichMedia3StreamFactory,
                    immichWorkingCacheManager = immichWorkingCacheManager,
                    remoteTransferQueue = remoteTransferQueue,
                    scopedMediaStorage = scopedMediaStorage,
                    exportDestinationManager = exportDestinationManager,
                    settingsPreferences = settingsPreferences,
                    imageLoader = imageLoader
                ) as T
            }
        }
    }
}
