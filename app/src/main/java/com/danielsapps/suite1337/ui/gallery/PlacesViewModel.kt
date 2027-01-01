package com.danielsapps.suite1337.ui.gallery

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.GallerySortOption
import com.danielsapps.suite1337.core.gallery.LocationCluster
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.OfflinePlacesClusterer
import com.danielsapps.suite1337.core.gallery.places.GeoTrackOverlay
import com.danielsapps.suite1337.core.gallery.places.GpxKmlTrackCodecAndInterpolator
import com.danielsapps.suite1337.core.gallery.places.NonDestructivePhotoGeotagger
import com.danielsapps.suite1337.core.gallery.places.PmtilesAndMapStyleBuilder
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class PlacesViewMode { MAP, GRID }

data class PlacesUiState(
    val isLoading: Boolean = true,
    val viewMode: PlacesViewMode = PlacesViewMode.MAP,
    val clusters: List<LocationCluster> = emptyList(),
    val activeClusterId: String? = null,
    val totalGeotaggedItems: Int = 0,
    val allVisiblePhotos: List<GalleryMediaItem> = emptyList(),
    val selectedItemIds: Set<String> = emptySet(),
    val trackOverlay: GeoTrackOverlay? = null,
    val installedPmtiles: List<File> = emptyList(),
    val activePmtilesPath: String? = null,
    val isGeotagModeActive: Boolean = false,
    val geotagCandidate: GalleryMediaItem? = null,
    val statusMessage: UiText? = null,
    val errorMessage: UiText? = null,
    val sortOption: GallerySortOption = GallerySortOption.DATE_DESC
) {
    val activeCluster: LocationCluster?
        get() = clusters.firstOrNull { it.id == activeClusterId }

    val activePmtilesFile: File?
        get() = activePmtilesPath?.let { path -> installedPmtiles.firstOrNull { it.absolutePath == path } }
}

class PlacesViewModel(
    private val repository: MediaStoreRepository,
    private val clusterer: OfflinePlacesClusterer,
    private val appContext: Context? = null,
    private val geotagger: NonDestructivePhotoGeotagger? = null,
    private val settingsPreferences: AppSettingsPreferences? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlacesUiState())
    val uiState: StateFlow<PlacesUiState> = _uiState.asStateFlow()

    init {
        refreshInstalledPmtiles()
        observeVisibleMediaForPlaces()
    }

    private fun observeVisibleMediaForPlaces() {
        val sortOptionFlow = settingsPreferences?.settingsFlow
            ?.map { it.sortOption }
            ?.distinctUntilChanged()
            ?: flowOf(GallerySortOption.DATE_DESC)
        viewModelScope.launch {
            combine(
                repository.observeAllMedia(),
                sortOptionFlow
            ) { visibleItems, sortOpt ->
                visibleItems to sortOpt
            }.collectLatest { (visibleItems, sortOpt) ->
                _uiState.update { it.copy(isLoading = it.clusters.isEmpty(), errorMessage = null, sortOption = sortOpt) }
                runCatching {
                    clusterer.buildLocationClusters(visibleItems, sortOption = sortOpt)
                }.onSuccess { clusters ->
                    val visibleItemIds = visibleItems.mapTo(HashSet(visibleItems.size)) { it.id }
                    val photosOnly = visibleItems.filter { !it.isVideo && !it.isAudio }
                    _uiState.update { current ->
                        val activeStillExists = clusters.any { it.id == current.activeClusterId }
                        current.copy(
                            isLoading = false,
                            clusters = clusters,
                            allVisiblePhotos = photosOnly,
                            activeClusterId = if (activeStillExists) current.activeClusterId else null,
                            selectedItemIds = current.selectedItemIds.intersect(visibleItemIds),
                            totalGeotaggedItems = clusters.sumOf { it.itemCount },
                            sortOption = sortOpt
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = err.message?.takeIf { msg -> msg.isNotBlank() }?.let { msg ->
                                UiText.DynamicString(msg)
                            } ?: UiText.StringResource(R.string.places_error_scan_failed)
                        )
                    }
                }
            }
        }
    }

    fun refreshPlaces() {
        refreshInstalledPmtiles()
        val sortOpt = settingsPreferences?.settingsState?.value?.sortOption ?: _uiState.value.sortOption
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, sortOption = sortOpt) }
            runCatching {
                val allItems = repository.loadAllVisibleMediaSnapshot()
                allItems to clusterer.buildLocationClusters(allItems, sortOption = sortOpt)
            }.onSuccess { (allItems, clusters) ->
                _uiState.update { current ->
                    val activeStillExists = clusters.any { it.id == current.activeClusterId }
                    current.copy(
                        isLoading = false,
                        clusters = clusters,
                        allVisiblePhotos = allItems.filter { !it.isVideo && !it.isAudio },
                        activeClusterId = if (activeStillExists) current.activeClusterId else null,
                        totalGeotaggedItems = clusters.sumOf { it.itemCount }
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = err.message?.takeIf { msg -> msg.isNotBlank() }?.let { msg ->
                            UiText.DynamicString(msg)
                        } ?: UiText.StringResource(R.string.places_error_scan_failed)
                    )
                }
            }
        }
    }

    fun setViewMode(mode: PlacesViewMode) {
        _uiState.update { it.copy(viewMode = mode) }
    }

    fun toggleGeotagMode() {
        _uiState.update {
            val next = !it.isGeotagModeActive
            it.copy(
                isGeotagModeActive = next,
                geotagCandidate = if (next) it.geotagCandidate ?: it.allVisiblePhotos.firstOrNull() else null
            )
        }
    }

    fun selectGeotagCandidate(item: GalleryMediaItem) {
        _uiState.update { it.copy(geotagCandidate = item, isGeotagModeActive = true) }
    }

    fun geotagItemAt(item: GalleryMediaItem, latitude: Double, longitude: Double) {
        val tagger = geotagger ?: return
        viewModelScope.launch {
            tagger.geotagPhotoCopy(item, latitude, longitude)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            statusMessage = UiText.StringResource(R.string.places_geotag_saved_msg, item.displayName)
                        )
                    }
                    refreshPlaces()
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            statusMessage = UiText.DynamicString(err.message ?: "Failed to save GPS tag")
                        )
                    }
                }
        }
    }

    fun importTrackOverlay(uri: Uri, displayName: String?) {
        val ctx = appContext ?: return
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { stream ->
                        GpxKmlTrackCodecAndInterpolator.parse(stream, displayName ?: "track.gpx")
                    } ?: error("Unable to open track file.")
                }
            }.onSuccess { track ->
                _uiState.update {
                    it.copy(
                        trackOverlay = track,
                        viewMode = PlacesViewMode.MAP,
                        statusMessage = UiText.StringResource(
                            R.string.places_track_loaded_msg,
                            track.name,
                            track.points.size
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(statusMessage = UiText.DynamicString(err.message ?: "Failed to parse GPX/KML"))
                }
            }
        }
    }

    fun batchGeotagFromActiveTrack() {
        val tagger = geotagger ?: return
        val track = _uiState.value.trackOverlay ?: return
        val photos = _uiState.value.allVisiblePhotos
        viewModelScope.launch {
            val result = tagger.batchGeotagFromTrack(photos, track)
            _uiState.update {
                it.copy(
                    statusMessage = UiText.StringResource(
                        R.string.places_batch_gpx_done,
                        result.taggedCount,
                        result.skippedCount
                    )
                )
            }
            if (result.taggedCount > 0) refreshPlaces()
        }
    }

    fun importPmtilesArchive(uri: Uri, displayName: String?) {
        val ctx = appContext ?: return
        viewModelScope.launch {
            PmtilesAndMapStyleBuilder.importPmtilesFromUri(ctx, uri, displayName)
                .onSuccess { file ->
                    refreshInstalledPmtiles()
                    _uiState.update {
                        it.copy(
                            activePmtilesPath = file.absolutePath,
                            viewMode = PlacesViewMode.MAP,
                            statusMessage = UiText.StringResource(R.string.places_pmtiles_imported, file.name)
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(statusMessage = UiText.DynamicString(err.message ?: "Invalid PMTiles file"))
                    }
                }
        }
    }

    fun selectPmtilesArchive(path: String?) {
        _uiState.update { it.copy(activePmtilesPath = path) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun refreshInstalledPmtiles() {
        val ctx = appContext ?: return
        val files = PmtilesAndMapStyleBuilder.listInstalledPmtiles(ctx)
        _uiState.update { cur ->
            val validActive = cur.activePmtilesPath?.takeIf { p -> files.any { it.absolutePath == p } }
                ?: files.firstOrNull()?.absolutePath
            cur.copy(installedPmtiles = files, activePmtilesPath = validActive)
        }
    }

    fun openCluster(clusterId: String) {
        _uiState.update { it.copy(activeClusterId = clusterId, selectedItemIds = emptySet()) }
    }

    fun closeCluster() {
        _uiState.update { it.copy(activeClusterId = null, selectedItemIds = emptySet()) }
    }

    fun toggleSelectItem(itemId: String) {
        _uiState.update { cur ->
            val next = if (itemId in cur.selectedItemIds) {
                cur.selectedItemIds - itemId
            } else {
                cur.selectedItemIds + itemId
            }
            cur.copy(selectedItemIds = next)
        }
    }

    fun clearSelection() {
        _uiState.update { it.copy(selectedItemIds = emptySet()) }
    }

    companion object {
        fun factory(
            repository: MediaStoreRepository,
            clusterer: OfflinePlacesClusterer,
            appContext: Context? = null,
            geotagger: NonDestructivePhotoGeotagger? = null,
            settingsPreferences: AppSettingsPreferences? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PlacesViewModel(
                    repository = repository,
                    clusterer = clusterer,
                    appContext = appContext,
                    geotagger = geotagger,
                    settingsPreferences = settingsPreferences
                ) as T
            }
        }
    }
}
