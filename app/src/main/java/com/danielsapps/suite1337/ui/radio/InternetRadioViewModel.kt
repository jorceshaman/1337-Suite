package com.danielsapps.suite1337.ui.radio

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.radio.InternetRadioRepository
import com.danielsapps.suite1337.core.radio.RadioBrowserClient
import com.danielsapps.suite1337.core.radio.RadioBrowserStationDto
import com.danielsapps.suite1337.core.radio.RadioDataUsageSnapshot
import com.danielsapps.suite1337.core.radio.RadioDataUsageTracker
import com.danielsapps.suite1337.core.radio.RadioFacetOption
import com.danielsapps.suite1337.core.radio.RadioLocalStationEvaluator
import com.danielsapps.suite1337.core.radio.RadioPlaylistCodec
import com.danielsapps.suite1337.core.radio.RadioSearchFilter
import com.danielsapps.suite1337.core.radio.RadioSortOption
import com.danielsapps.suite1337.core.radio.RadioTopListKind
import com.danielsapps.suite1337.core.radio.RadioUpvoteResult
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator
import com.danielsapps.suite1337.core.radio.dvr.ActiveDvrSessionSnapshot
import com.danielsapps.suite1337.core.radio.dvr.LiveDvrRequest
import com.danielsapps.suite1337.core.radio.dvr.LiveStreamDvrManager
import com.danielsapps.suite1337.core.radio.schedule.RadioScheduleCoordinator
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinProtocol
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.RadioHeadsetPauseBehavior
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.data.local.InternetRadioDao
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioSongHistoryEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.ceil

enum class InternetRadioTab {
    FAVORITES,
    CATALOG,
    HISTORY,
    DVR_ALARMS;

    companion object {
        fun fromArg(raw: String?): InternetRadioTab =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: FAVORITES
    }
}

data class InternetRadioUiState(
    val selectedTab: InternetRadioTab = InternetRadioTab.FAVORITES,
    val selectedFolder: String = FOLDER_ALL,
    val stations: List<RadioStationEntity> = emptyList(),
    val filteredLocalStations: List<RadioStationEntity> = emptyList(),
    val localFilter: RadioSearchFilter = RadioSearchFilter(sortOption = RadioSortOption.MY_STAR_RATING),
    val localSortOption: RadioSortOption = RadioSortOption.POPULARITY_CLICKS,
    val songHistory: List<RadioSongHistoryEntity> = emptyList(),
    val alarms: List<RadioAlarmEntity> = emptyList(),
    val schedules: List<RadioScheduleEntity> = emptyList(),
    val activeDvrSessions: List<ActiveDvrSessionSnapshot> = emptyList(),
    val catalogResults: List<RadioBrowserStationDto> = emptyList(),
    val catalogFilter: RadioSearchFilter = RadioSearchFilter(sortOption = RadioSortOption.POPULARITY_CLICKS),
    val catalogSortOption: RadioSortOption = RadioSortOption.POPULARITY_CLICKS,
    val catalogTopList: RadioTopListKind = RadioTopListKind.TOP_CLICK,
    val catalogLoading: Boolean = false,
    val catalogLoadingMore: Boolean = false,
    val catalogHasMore: Boolean = false,
    val catalogError: String? = null,
    val countries: List<RadioFacetOption> = emptyList(),
    val statesForCountry: List<RadioFacetOption> = emptyList(),
    val statesLoading: Boolean = false,
    val languages: List<RadioFacetOption> = emptyList(),
    val tags: List<RadioFacetOption> = emptyList(),
    val tagAutocompleteResults: List<RadioFacetOption> = emptyList(),
    val codecs: List<RadioFacetOption> = emptyList(),
    val localeCountryCode: String = Locale.getDefault().country,
    val dataUsage: RadioDataUsageSnapshot = RadioDataUsageSnapshot(),
    val audioSession: FolderAudioSessionState = FolderAudioSessionState(),
    val settings: AppSettings = AppSettings(),
    val canScheduleExactAlarms: Boolean = true,
    val volumeBoostPercent: Int = 0
) {
    companion object {
        const val FOLDER_ALL = "__ALL__"
        const val FOLDER_FAVORITES = "__FAV__"
        const val FOLDER_UNFILED = "__UNFILED__"
    }
}

private data class CatalogStateSlice(
    val results: List<RadioBrowserStationDto> = emptyList(),
    val filter: RadioSearchFilter = RadioSearchFilter(sortOption = RadioSortOption.POPULARITY_CLICKS),
    val sortOption: RadioSortOption = RadioSortOption.POPULARITY_CLICKS,
    val topList: RadioTopListKind = RadioTopListKind.TOP_CLICK,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null
)

private data class FacetStateSlice(
    val countries: List<RadioFacetOption> = emptyList(),
    val states: List<RadioFacetOption> = emptyList(),
    val statesLoading: Boolean = false,
    val languages: List<RadioFacetOption> = emptyList(),
    val tags: List<RadioFacetOption> = emptyList(),
    val tagAutocomplete: List<RadioFacetOption> = emptyList(),
    val codecs: List<RadioFacetOption> = emptyList()
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class InternetRadioViewModel(
    private val appContext: Context,
    private val repository: InternetRadioRepository,
    private val browserClient: RadioBrowserClient,
    private val radioDao: InternetRadioDao,
    val audioSessionController: FolderAudioSessionController,
    private val dataUsageTracker: RadioDataUsageTracker,
    private val dvrManager: LiveStreamDvrManager,
    private val scheduleCoordinator: RadioScheduleCoordinator,
    val alarmCoordinator: RadioAlarmCoordinator,
    private val settingsPreferences: AppSettingsPreferences,
    private val exportDestinationManager: ExportDestinationManager,
    private val volumeBoosterEngine: VolumeBoosterEngine? = null,
    initialTabName: String? = null
) : ViewModel() {

    private val tabFlow = MutableStateFlow(InternetRadioTab.fromArg(initialTabName))
    private val folderFlow = MutableStateFlow(InternetRadioUiState.FOLDER_ALL)
    private val localFilterFlow = MutableStateFlow(RadioSearchFilter(sortOption = RadioSortOption.POPULARITY_CLICKS))
    private val localSortFlow = MutableStateFlow(RadioSortOption.POPULARITY_CLICKS)
    private val localRandomSeedFlow = MutableStateFlow(0L)

    private val catalogStateFlow = MutableStateFlow(CatalogStateSlice())
    private val catalogQueryTriggerFlow = MutableStateFlow(RadioSearchFilter(sortOption = RadioSortOption.POPULARITY_CLICKS))
    private val catalogSearchEpochFlow = MutableStateFlow(0L)

    private val facetStateFlow = MutableStateFlow(FacetStateSlice())
    private val tagPrefixFlow = MutableStateFlow("")
    private val exactAlarmPermFlow = MutableStateFlow(alarmCoordinator.canScheduleExactAlarms())
    private val localeCountryCode: String = Locale.getDefault().country.orEmpty()

    private var catalogLoadedOnce = false
    private var facetsLoadedOnce = false

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 12)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    private val localCollectionFlow = combine(
        repository.observeUnifiedStations(includeSubsonicServerId = JellyfinProtocol.DEFAULT_SERVER_ID),
        folderFlow,
        localFilterFlow,
        localSortFlow,
        localRandomSeedFlow
    ) { allStations, folderKey, filter, sortOpt, seed ->
        val folderScoped = when (folderKey) {
            InternetRadioUiState.FOLDER_ALL -> allStations
            InternetRadioUiState.FOLDER_FAVORITES -> allStations.filter { it.isFavorite }
            InternetRadioUiState.FOLDER_UNFILED -> allStations.filter { it.folderName.isBlank() }
            else -> allStations.filter { it.folderName.equals(folderKey, ignoreCase = true) }
        }
        allStations to RadioLocalStationEvaluator.filterAndSort(folderScoped, filter, sortOpt, seed)
    }

    private val boostPercentFlow: StateFlow<Int> = volumeBoosterEngine?.state?.let { stFlow ->
        MutableStateFlow(stFlow.value.boostPercent).also { out ->
            viewModelScope.launch { stFlow.collect { out.value = it.boostPercent } }
        }
    } ?: MutableStateFlow(0)

    val uiState: StateFlow<InternetRadioUiState> = combine(
        combine(tabFlow, folderFlow, localCollectionFlow, localFilterFlow, localSortFlow) { tab, folder, pair, lf, ls ->
            listOf<Any?>(tab, folder, pair.first, pair.second, lf, ls)
        },
        combine(
            repository.observeSongHistory(500),
            radioDao.observeAlarms(),
            radioDao.observeSchedules(),
            dvrManager.activeSessions
        ) { hist, alarms, scheds, dvrMap ->
            listOf<Any?>(hist, alarms, scheds, dvrMap.values.toList())
        },
        combine(catalogStateFlow, facetStateFlow) { cat, fac -> cat to fac },
        combine(
            dataUsageTracker.usageState,
            audioSessionController.state,
            settingsPreferences.settingsFlow,
            exactAlarmPermFlow,
            boostPercentFlow
        ) { usage, audio, settings, exactPerm, boostPct ->
            listOf<Any?>(usage, audio, settings, exactPerm, boostPct)
        }
    ) { localSlice, dataSlice, catAndFac, miscSlice ->
        val cat = catAndFac.first
        val fac = catAndFac.second
        @Suppress("UNCHECKED_CAST")
        InternetRadioUiState(
            selectedTab = localSlice[0] as InternetRadioTab,
            selectedFolder = localSlice[1] as String,
            stations = localSlice[2] as List<RadioStationEntity>,
            filteredLocalStations = localSlice[3] as List<RadioStationEntity>,
            localFilter = localSlice[4] as RadioSearchFilter,
            localSortOption = localSlice[5] as RadioSortOption,
            songHistory = dataSlice[0] as List<RadioSongHistoryEntity>,
            alarms = dataSlice[1] as List<RadioAlarmEntity>,
            schedules = dataSlice[2] as List<RadioScheduleEntity>,
            activeDvrSessions = dataSlice[3] as List<ActiveDvrSessionSnapshot>,
            catalogResults = cat.results,
            catalogFilter = cat.filter,
            catalogSortOption = cat.sortOption,
            catalogTopList = cat.topList,
            catalogLoading = cat.loading,
            catalogLoadingMore = cat.loadingMore,
            catalogHasMore = cat.hasMore,
            catalogError = cat.error,
            countries = fac.countries,
            statesForCountry = fac.states,
            statesLoading = fac.statesLoading,
            languages = fac.languages,
            tags = fac.tags,
            tagAutocompleteResults = fac.tagAutocomplete,
            codecs = fac.codecs,
            localeCountryCode = localeCountryCode,
            dataUsage = miscSlice[0] as RadioDataUsageSnapshot,
            audioSession = miscSlice[1] as FolderAudioSessionState,
            settings = miscSlice[2] as AppSettings,
            canScheduleExactAlarms = miscSlice[3] as Boolean,
            volumeBoostPercent = miscSlice[4] as Int
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = InternetRadioUiState(selectedTab = InternetRadioTab.fromArg(initialTabName))
    )

    init {
        viewModelScope.launch { runCatching { dataUsageTracker.hydrateFromDao() } }
        // Debounced reactive catalog search pipeline (250 ms + flatMapLatest cancels stale queries)
        viewModelScope.launch {
            combine(catalogQueryTriggerFlow, catalogSearchEpochFlow) { filter, epoch -> filter to epoch }
                .debounce(250L)
                .distinctUntilChanged()
                .flatMapLatest { (filter, epoch) ->
                    if (!catalogLoadedOnce || epoch == 0L) flowOf(Unit)
                    else flow {
                        executeCatalogSearch(filter, append = false)
                        emit(Unit)
                    }
                }
                .collect { /* state updated inside executeCatalogSearch */ }
        }
        // Debounced tag prefix autocomplete pipeline
        viewModelScope.launch {
            tagPrefixFlow
                .debounce(250L)
                .distinctUntilChanged()
                .flatMapLatest { prefix ->
                    val clean = prefix.trim()
                    if (clean.length < 2) {
                        flowOf(emptyList())
                    } else {
                        flow {
                            val rows = runCatching { browserClient.searchTagsByPrefix(clean, limit = 40) }
                                .getOrDefault(emptyList())
                            emit(rows)
                        }
                    }
                }
                .collect { rows ->
                    facetStateFlow.value = facetStateFlow.value.copy(tagAutocomplete = rows)
                }
        }
        if (tabFlow.value == InternetRadioTab.CATALOG) {
            ensureCatalogLoaded()
        }
    }

    fun selectTab(tab: InternetRadioTab) {
        tabFlow.value = tab
        if (tab == InternetRadioTab.CATALOG) ensureCatalogLoaded()
        if (tab == InternetRadioTab.DVR_ALARMS) refreshExactAlarmPermission()
    }

    fun selectFolder(folderKey: String) {
        folderFlow.value = folderKey
    }

    fun refreshExactAlarmPermission() {
        exactAlarmPermFlow.value = alarmCoordinator.canScheduleExactAlarms()
    }

    fun setHideStationLogos(hide: Boolean) = viewModelScope.launch {
        settingsPreferences.setRadioHideStationLogos(hide)
    }

    fun setHeadsetPauseBehavior(behavior: RadioHeadsetPauseBehavior) = viewModelScope.launch {
        settingsPreferences.setRadioHeadsetPauseBehavior(behavior)
    }

    fun resetDataMeter() = viewModelScope.launch { dataUsageTracker.resetUsageCounters() }

    // ---- Playback ----

    fun playStation(station: RadioStationEntity) {
        audioSessionController.playRadioStation(station)
        _events.tryEmit(UiText.StringResource(R.string.radio_status_playing_live, station.name))
    }

    fun playCatalogStation(dto: RadioBrowserStationDto) = playStation(dto.toEntity())

    fun stopPlayback() = audioSessionController.pause()

    fun buildActiveCastSpec(): DlnaCastMediaSpec? {
        val session = uiState.value.audioSession
        val track = session.currentTrack ?: return null
        val raw = track.uri.toString()
        val isHttp = raw.startsWith("http://", true) || raw.startsWith("https://", true)
        return DlnaCastMediaSpec(
            sourceUri = raw,
            title = session.activeRadioStreamTitle?.ifBlank { session.activeRadioStationName.orEmpty() }
                ?: track.displayName,
            artistOrSubtitle = session.activeRadioStationName ?: session.folderName,
            displayFileName = track.displayName,
            mimeType = track.mimeType.ifBlank { "audio/mpeg" },
            isVideo = false,
            durationMs = 0L,
            sizeBytes = -1L,
            directHttpUrlIfUnauthenticated = if (isHttp) raw else null
        )
    }

    // ---- Station Management, Ratings & Upvotes ----

    fun saveCatalogStation(dto: RadioBrowserStationDto, folderName: String = "") = viewModelScope.launch {
        repository.saveFromCatalog(dto, folderName = folderName, isFavorite = true)
        _events.tryEmit(UiText.StringResource(R.string.radio_status_saved_station, dto.name))
    }

    fun addCustomStation(name: String, streamUrl: String, folderName: String, faviconUrl: String) = viewModelScope.launch {
        if (!RadioPlaylistCodec.isHttpOrHttpsUrl(streamUrl)) {
            _events.tryEmit(UiText.StringResource(R.string.radio_custom_url_invalid))
            return@launch
        }
        val saved = repository.addCustomStation(name, streamUrl, folderName, faviconUrl)
        _events.tryEmit(UiText.StringResource(R.string.radio_status_saved_station, saved.name))
    }

    fun updateStationMeta(station: RadioStationEntity, name: String, folderName: String, eqPresetId: String?) = viewModelScope.launch {
        repository.saveStation(
            station.copy(
                name = name.trim().ifBlank { station.name },
                folderName = folderName.trim(),
                eqPresetId = eqPresetId?.takeIf { it.isNotBlank() }
            )
        )
    }

    fun toggleFavorite(station: RadioStationEntity) = viewModelScope.launch { repository.toggleFavorite(station) }

    fun deleteStation(stationId: String) = viewModelScope.launch { repository.deleteStation(stationId) }

    fun setStationRating(station: RadioStationEntity, rating: Int) = viewModelScope.launch {
        val nextRating = if (station.userRating == rating) 0 else rating.coerceIn(0, 5)
        repository.setUserRating(station, nextRating)
        _events.tryEmit(
            if (nextRating == 0) UiText.StringResource(R.string.radio_status_rating_cleared, station.name)
            else UiText.StringResource(R.string.radio_status_rated, station.name, nextRating)
        )
    }

    fun upvoteStation(stationUuid: String, stationName: String, fallback: RadioStationEntity? = null) = viewModelScope.launch {
        when (val result = repository.upvoteStation(stationUuid, fallback)) {
            is RadioUpvoteResult.Success -> {
                catalogStateFlow.value = catalogStateFlow.value.copy(
                    results = catalogStateFlow.value.results.map { dto ->
                        if (dto.stationUuid == stationUuid) dto.copy(votes = dto.votes + 1) else dto
                    }
                )
                _events.tryEmit(UiText.StringResource(R.string.radio_status_upvote_ok, stationName))
            }
            is RadioUpvoteResult.Cooldown -> {
                val mins = ceil(result.remainingMs / 60_000.0).toInt().coerceAtLeast(1)
                _events.tryEmit(UiText.PluralResource(R.plurals.radio_status_upvote_cooldown, mins, mins))
            }
            is RadioUpvoteResult.Failed -> {
                _events.tryEmit(UiText.StringResource(R.string.radio_status_upvote_failed, result.message))
            }
        }
    }

    fun importPlaylistFromUri(uri: Uri) = viewModelScope.launch {
        runCatching {
            val content = withContext(Dispatchers.IO) {
                appContext.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("Empty stream")
            }
            val ext = uri.lastPathSegment?.substringAfterLast('.', "").orEmpty()
            repository.importPlaylistContent(content, ext)
        }.onSuccess { count ->
            _events.tryEmit(UiText.StringResource(R.string.radio_status_imported_count, count))
        }.onFailure {
            _events.tryEmit(UiText.StringResource(R.string.radio_status_import_failed))
        }
    }

    fun exportPlaylist(formatExt: String = "m3u8") = viewModelScope.launch {
        runCatching {
            val ext = formatExt.lowercase()
            val payload = repository.exportAllStations(ext)
            val tmp = File(appContext.cacheDir, "radio_export_${System.currentTimeMillis()}.$ext")
            withContext(Dispatchers.IO) { tmp.writeText(payload, Charsets.UTF_8) }
            try {
                val fileName = "1337_radio_stations.$ext"
                val mime = when (ext) {
                    "pls" -> "audio/x-scpls"
                    "xspf" -> "application/xspf+xml"
                    else -> "application/x-mpegURL"
                }
                exportDestinationManager.exportFile(
                    sourceFile = tmp,
                    extension = ext,
                    mimeType = mime,
                    filenameContext = ExportFilenameContext(originalName = fileName, tool = "InternetRadio"),
                    explicitRelativePath = "Music/1337 Suite/Radio Playlists",
                    useDirectDisplayName = fileName,
                    recordInTransferRegistry = false
                )
                "Music/1337 Suite/Radio Playlists/$fileName"
            } finally {
                runCatching { tmp.delete() }
            }
        }.onSuccess { path ->
            _events.tryEmit(UiText.StringResource(R.string.radio_status_exported_ok, path))
        }.onFailure {
            _events.tryEmit(UiText.StringResource(R.string.radio_status_export_failed))
        }
    }

    // ---- Facets, Multi-Facet Catalog Search & Offline Local Filtering ----

    fun ensureCatalogLoaded() {
        ensureFacetsLoaded()
        if (!catalogLoadedOnce) {
            catalogLoadedOnce = true
            val initial = catalogStateFlow.value.filter
            viewModelScope.launch { executeCatalogSearch(initial, append = false) }
        }
    }

    fun ensureFacetsLoaded() {
        if (facetsLoadedOnce) return
        facetsLoadedOnce = true
        viewModelScope.launch {
            runCatching { browserClient.fetchCountries() }.onSuccess {
                facetStateFlow.value = facetStateFlow.value.copy(countries = it)
            }
            runCatching { browserClient.fetchLanguages() }.onSuccess {
                facetStateFlow.value = facetStateFlow.value.copy(languages = it)
            }
            runCatching { browserClient.fetchTopTags(limit = 250) }.onSuccess {
                facetStateFlow.value = facetStateFlow.value.copy(tags = it)
            }
            runCatching { browserClient.fetchCodecs() }.onSuccess {
                facetStateFlow.value = facetStateFlow.value.copy(codecs = it)
            }
        }
    }

    fun loadStatesForCountry(countryName: String) {
        val clean = countryName.trim()
        if (clean.isEmpty()) {
            facetStateFlow.value = facetStateFlow.value.copy(states = emptyList(), statesLoading = false)
            return
        }
        facetStateFlow.value = facetStateFlow.value.copy(statesLoading = true)
        viewModelScope.launch {
            val rows = runCatching { browserClient.fetchStatesForCountry(clean) }.getOrDefault(emptyList())
            facetStateFlow.value = facetStateFlow.value.copy(states = rows, statesLoading = false)
        }
    }

    fun onTagPrefixChanged(prefix: String) {
        tagPrefixFlow.value = prefix
    }

    fun onCatalogQueryChanged(newQuery: String) {
        catalogLoadedOnce = true
        val nextFilter = catalogStateFlow.value.filter.copy(query = newQuery)
        catalogStateFlow.value = catalogStateFlow.value.copy(filter = nextFilter)
        catalogQueryTriggerFlow.value = nextFilter
        catalogSearchEpochFlow.value++
    }

    fun applyCatalogFilter(filter: RadioSearchFilter) {
        catalogLoadedOnce = true
        val sortOpt = filter.sortOption ?: catalogStateFlow.value.sortOption
        val merged = filter.copy(sortOption = sortOpt, order = sortOpt.apiOrder ?: filter.order, reverse = sortOpt.apiReverse)
        catalogStateFlow.value = catalogStateFlow.value.copy(filter = merged, sortOption = sortOpt)
        viewModelScope.launch { executeCatalogSearch(merged, append = false) }
    }

    fun selectCatalogSort(sortOption: RadioSortOption) {
        val safeSort = if (sortOption.isLocalOnly) RadioSortOption.POPULARITY_CLICKS else sortOption
        val topKind = when (safeSort) {
            RadioSortOption.COMMUNITY_VOTES -> RadioTopListKind.TOP_VOTE
            RadioSortOption.RECENTLY_UPDATED -> RadioTopListKind.LAST_CHANGE
            else -> RadioTopListKind.TOP_CLICK
        }
        val nextFilter = catalogStateFlow.value.filter.copy(
            sortOption = safeSort,
            order = safeSort.apiOrder ?: "clickcount",
            reverse = safeSort.apiReverse
        )
        catalogStateFlow.value = catalogStateFlow.value.copy(filter = nextFilter, sortOption = safeSort, topList = topKind)
        catalogLoadedOnce = true
        viewModelScope.launch { executeCatalogSearch(nextFilter, append = false) }
    }

    fun toggleMyCountryFilter(isLocalTab: Boolean) {
        ensureFacetsLoaded()
        val cc = localeCountryCode.trim().uppercase(Locale.US)
        if (cc.length != 2) return
        val countryName = facetStateFlow.value.countries
            .firstOrNull { it.code.equals(cc, ignoreCase = true) }?.name
            ?: Locale("", cc).getDisplayCountry(Locale.getDefault()).ifBlank { cc }
        if (isLocalTab) {
            val cur = localFilterFlow.value
            localFilterFlow.value = if (cur.countryCode.equals(cc, ignoreCase = true)) {
                cur.copy(countryCode = "", countryName = "", stateRegion = "")
            } else {
                cur.copy(countryCode = cc, countryName = countryName, stateRegion = "")
            }
        } else {
            val cur = catalogStateFlow.value.filter
            val next = if (cur.countryCode.equals(cc, ignoreCase = true)) {
                cur.copy(countryCode = "", countryName = "", stateRegion = "")
            } else {
                cur.copy(countryCode = cc, countryName = countryName, stateRegion = "")
            }
            applyCatalogFilter(next)
        }
    }

    fun loadMoreCatalog() {
        val snap = catalogStateFlow.value
        if (snap.loading || snap.loadingMore || !snap.hasMore) return
        viewModelScope.launch { executeCatalogSearch(snap.filter, append = true) }
    }

    fun onLocalQueryChanged(newQuery: String) {
        localFilterFlow.value = localFilterFlow.value.copy(query = newQuery)
    }

    fun applyLocalFilter(filter: RadioSearchFilter) {
        localFilterFlow.value = filter
    }

    fun selectLocalSort(sortOption: RadioSortOption) {
        localSortFlow.value = sortOption
        if (sortOption == RadioSortOption.RANDOM_DISCOVER) {
            localRandomSeedFlow.value = System.nanoTime()
        }
    }

    private suspend fun executeCatalogSearch(filter: RadioSearchFilter, append: Boolean) {
        val prev = catalogStateFlow.value
        val offset = if (append) prev.results.size else 0
        catalogStateFlow.value = prev.copy(
            loading = !append,
            loadingMore = append,
            error = null
        )
        runCatching {
            browserClient.searchStations(filter, offset = offset, limit = RadioSearchFilter.DEFAULT_PAGE_SIZE)
        }.onSuccess { rows ->
            val merged = if (append) {
                (catalogStateFlow.value.results + rows).distinctBy { it.stationUuid.ifBlank { it.url } }
            } else {
                rows
            }
            catalogStateFlow.value = catalogStateFlow.value.copy(
                results = merged,
                loading = false,
                loadingMore = false,
                hasMore = rows.size >= RadioSearchFilter.DEFAULT_PAGE_SIZE,
                error = null
            )
        }.onFailure { err ->
            catalogStateFlow.value = catalogStateFlow.value.copy(
                loading = false,
                loadingMore = false,
                error = err.message ?: "Network error"
            )
        }
    }

    fun searchCatalogBySongTitle(rawTitle: String) {
        selectTab(InternetRadioTab.CATALOG)
        val next = catalogStateFlow.value.filter.copy(query = rawTitle.trim())
        applyCatalogFilter(next)
    }

    // ---- Song History ----

    fun deleteHistoryEntry(id: Long) = viewModelScope.launch { repository.deleteHistoryEntry(id) }
    fun clearHistory() = viewModelScope.launch { repository.clearHistory() }

    // ---- DVR, Schedules & Alarms ----

    fun startDvrRecording(
        station: RadioStationEntity,
        containerExt: String,
        durationMinutes: Int,
        autoSplitOnIcyChange: Boolean
    ) {
        dvrManager.startRecording(
            LiveDvrRequest(
                stationId = station.stationId,
                stationName = station.name,
                streamUrl = station.effectiveStreamUrl,
                containerExt = containerExt,
                durationMinutes = durationMinutes.coerceAtLeast(0),
                autoSplitOnIcyChange = autoSplitOnIcyChange,
                isHlsOrVideoStream = station.isHls || RadioPlaylistCodec.looksLikeHlsUrl(station.effectiveStreamUrl),
                customUserAgent = station.customUserAgent
            )
        )
        _events.tryEmit(UiText.StringResource(R.string.radio_status_dvr_started, station.name))
    }

    fun stopDvrRecording(jobId: String) {
        dvrManager.stopRecording(jobId)
        _events.tryEmit(UiText.StringResource(R.string.radio_status_dvr_stopped))
    }

    fun chasePlayDvr(jobId: String, stationName: String) {
        val file = dvrManager.getActiveStagingFile(jobId) ?: return
        audioSessionController.playLiveDvrChaseStream(file, stationName)
    }

    fun saveSchedule(schedule: RadioScheduleEntity) = viewModelScope.launch { scheduleCoordinator.upsertAndArm(schedule) }
    fun toggleScheduleEnabled(scheduleId: String, enabled: Boolean) = viewModelScope.launch { scheduleCoordinator.setEnabled(scheduleId, enabled) }
    fun deleteSchedule(scheduleId: String) = viewModelScope.launch { scheduleCoordinator.deleteSchedule(scheduleId) }
    fun saveAlarm(alarm: RadioAlarmEntity) = viewModelScope.launch {
        alarmCoordinator.upsertAndArm(alarm)
        refreshExactAlarmPermission()
    }
    fun toggleAlarmEnabled(alarmId: String, enabled: Boolean) = viewModelScope.launch {
        alarmCoordinator.setEnabled(alarmId, enabled)
        refreshExactAlarmPermission()
    }
    fun deleteAlarm(alarmId: String) = viewModelScope.launch { alarmCoordinator.deleteAlarm(alarmId) }

    companion object {
        fun factory(
            context: Context,
            repository: InternetRadioRepository,
            browserClient: RadioBrowserClient,
            radioDao: InternetRadioDao,
            audioSessionController: FolderAudioSessionController,
            dataUsageTracker: RadioDataUsageTracker,
            dvrManager: LiveStreamDvrManager,
            scheduleCoordinator: RadioScheduleCoordinator,
            alarmCoordinator: RadioAlarmCoordinator,
            settingsPreferences: AppSettingsPreferences,
            exportDestinationManager: ExportDestinationManager,
            volumeBoosterEngine: VolumeBoosterEngine? = null,
            initialTabName: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = InternetRadioViewModel(
                appContext = context.applicationContext,
                repository = repository,
                browserClient = browserClient,
                radioDao = radioDao,
                audioSessionController = audioSessionController,
                dataUsageTracker = dataUsageTracker,
                dvrManager = dvrManager,
                scheduleCoordinator = scheduleCoordinator,
                alarmCoordinator = alarmCoordinator,
                settingsPreferences = settingsPreferences,
                exportDestinationManager = exportDestinationManager,
                volumeBoosterEngine = volumeBoosterEngine,
                initialTabName = initialTabName
            ) as T
        }
    }
}
