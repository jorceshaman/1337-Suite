package com.danielsapps.suite1337.ui.radio

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.core.radio.InternetRadioRepository
import com.danielsapps.suite1337.core.radio.RadioBrowserClient
import com.danielsapps.suite1337.core.radio.RadioBrowserStationDto
import com.danielsapps.suite1337.core.radio.RadioDataUsageSnapshot
import com.danielsapps.suite1337.core.radio.RadioDataUsageTracker
import com.danielsapps.suite1337.core.radio.RadioFacetOption
import com.danielsapps.suite1337.core.radio.RadioPlaylistCodec
import com.danielsapps.suite1337.core.radio.RadioSearchFilter
import com.danielsapps.suite1337.core.radio.RadioTopListKind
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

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
    val songHistory: List<RadioSongHistoryEntity> = emptyList(),
    val alarms: List<RadioAlarmEntity> = emptyList(),
    val schedules: List<RadioScheduleEntity> = emptyList(),
    val activeDvrSessions: List<ActiveDvrSessionSnapshot> = emptyList(),
    val catalogResults: List<RadioBrowserStationDto> = emptyList(),
    val catalogFilter: RadioSearchFilter = RadioSearchFilter(),
    val catalogTopList: RadioTopListKind = RadioTopListKind.TOP_VOTE,
    val catalogLoading: Boolean = false,
    val catalogError: String? = null,
    val countries: List<RadioFacetOption> = emptyList(),
    val languages: List<RadioFacetOption> = emptyList(),
    val tags: List<RadioFacetOption> = emptyList(),
    val dataUsage: RadioDataUsageSnapshot = RadioDataUsageSnapshot(),
    val audioSession: FolderAudioSessionState = FolderAudioSessionState(),
    val settings: AppSettings = AppSettings(),
    val canScheduleExactAlarms: Boolean = true
) {
    companion object {
        const val FOLDER_ALL = "__ALL__"
        const val FOLDER_FAVORITES = "__FAV__"
        const val FOLDER_UNFILED = "__UNFILED__"
    }
}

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
    initialTabName: String? = null
) : ViewModel() {

    private val tabFlow = MutableStateFlow(InternetRadioTab.fromArg(initialTabName))
    private val folderFlow = MutableStateFlow(InternetRadioUiState.FOLDER_ALL)
    private val catalogResultsFlow = MutableStateFlow<List<RadioBrowserStationDto>>(emptyList())
    private val catalogFilterFlow = MutableStateFlow(RadioSearchFilter())
    private val catalogTopListFlow = MutableStateFlow(RadioTopListKind.TOP_VOTE)
    private val catalogLoadingFlow = MutableStateFlow(false)
    private val catalogErrorFlow = MutableStateFlow<String?>(null)
    private val countriesFlow = MutableStateFlow<List<RadioFacetOption>>(emptyList())
    private val languagesFlow = MutableStateFlow<List<RadioFacetOption>>(emptyList())
    private val tagsFlow = MutableStateFlow<List<RadioFacetOption>>(emptyList())
    private val exactAlarmPermFlow = MutableStateFlow(alarmCoordinator.canScheduleExactAlarms())
    private var catalogLoadedOnce = false
    private var facetsLoadedOnce = false

    private val _events = MutableSharedFlow<UiText>(extraBufferCapacity = 8)
    val events: SharedFlow<UiText> = _events.asSharedFlow()

    val uiState: StateFlow<InternetRadioUiState> = combine(
        tabFlow,
        folderFlow,
        repository.observeUnifiedStations(includeSubsonicServerId = JellyfinProtocol.DEFAULT_SERVER_ID),
        repository.observeSongHistory(500),
        radioDao.observeAlarms(),
        radioDao.observeSchedules(),
        dvrManager.activeSessions,
        catalogResultsFlow,
        catalogFilterFlow,
        catalogTopListFlow,
        catalogLoadingFlow,
        catalogErrorFlow,
        countriesFlow,
        languagesFlow,
        tagsFlow,
        dataUsageTracker.usageState,
        audioSessionController.state,
        settingsPreferences.settingsFlow,
        exactAlarmPermFlow
    ) { vals ->
        @Suppress("UNCHECKED_CAST")
        val dvrMap = vals[6] as Map<String, ActiveDvrSessionSnapshot>
        @Suppress("UNCHECKED_CAST")
        InternetRadioUiState(
            selectedTab = vals[0] as InternetRadioTab,
            selectedFolder = vals[1] as String,
            stations = vals[2] as List<RadioStationEntity>,
            songHistory = vals[3] as List<RadioSongHistoryEntity>,
            alarms = vals[4] as List<RadioAlarmEntity>,
            schedules = vals[5] as List<RadioScheduleEntity>,
            activeDvrSessions = dvrMap.values.toList(),
            catalogResults = vals[7] as List<RadioBrowserStationDto>,
            catalogFilter = vals[8] as RadioSearchFilter,
            catalogTopList = vals[9] as RadioTopListKind,
            catalogLoading = vals[10] as Boolean,
            catalogError = vals[11] as String?,
            countries = vals[12] as List<RadioFacetOption>,
            languages = vals[13] as List<RadioFacetOption>,
            tags = vals[14] as List<RadioFacetOption>,
            dataUsage = vals[15] as RadioDataUsageSnapshot,
            audioSession = vals[16] as FolderAudioSessionState,
            settings = vals[17] as AppSettings,
            canScheduleExactAlarms = vals[18] as Boolean
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = InternetRadioUiState(selectedTab = InternetRadioTab.fromArg(initialTabName))
    )

    init {
        viewModelScope.launch {
            runCatching { dataUsageTracker.hydrateFromDao() }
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

    fun resetDataMeter() = viewModelScope.launch {
        dataUsageTracker.resetUsageCounters()
    }

    // ---- Playback ----

    fun playStation(station: RadioStationEntity) {
        audioSessionController.playRadioStation(station)
        _events.tryEmit(UiText.StringResource(R.string.radio_status_playing_live, station.name))
    }

    fun playCatalogStation(dto: RadioBrowserStationDto) {
        playStation(dto.toEntity())
    }

    fun stopPlayback() {
        audioSessionController.pause()
    }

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

    // ---- Station Management ----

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

    fun toggleFavorite(station: RadioStationEntity) = viewModelScope.launch {
        repository.toggleFavorite(station)
    }

    fun deleteStation(stationId: String) = viewModelScope.launch {
        repository.deleteStation(stationId)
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

    // ---- Catalog Search ----

    fun ensureCatalogLoaded() {
        if (!facetsLoadedOnce) {
            facetsLoadedOnce = true
            viewModelScope.launch {
                runCatching { browserClient.fetchCountries() }.onSuccess { countriesFlow.value = it.take(80) }
                runCatching { browserClient.fetchLanguages() }.onSuccess { languagesFlow.value = it.take(60) }
                runCatching { browserClient.fetchTopTags(limit = 60) }.onSuccess { tagsFlow.value = it }
            }
        }
        if (!catalogLoadedOnce) {
            catalogLoadedOnce = true
            loadCatalogTopList(catalogTopListFlow.value)
        }
    }

    fun loadCatalogTopList(kind: RadioTopListKind) = viewModelScope.launch {
        catalogTopListFlow.value = kind
        catalogFilterFlow.value = catalogFilterFlow.value.copy(query = "", countryCode = "", language = "", tag = "", codec = "")
        catalogLoadingFlow.value = true
        catalogErrorFlow.value = null
        runCatching { browserClient.fetchTopStations(kind, limit = 60) }
            .onSuccess { catalogResultsFlow.value = it }
            .onFailure { catalogErrorFlow.value = it.message ?: "Network error" }
        catalogLoadingFlow.value = false
    }

    fun searchCatalog(filter: RadioSearchFilter, append: Boolean = false) = viewModelScope.launch {
        catalogFilterFlow.value = filter
        catalogLoadingFlow.value = true
        catalogErrorFlow.value = null
        val offset = if (append) catalogResultsFlow.value.size else 0
        runCatching { browserClient.searchStations(filter, offset = offset, limit = 60) }
            .onSuccess { rows ->
                catalogResultsFlow.value = if (append) {
                    (catalogResultsFlow.value + rows).distinctBy { it.stationUuid.ifBlank { it.url } }
                } else rows
            }
            .onFailure { catalogErrorFlow.value = it.message ?: "Network error" }
        catalogLoadingFlow.value = false
    }

    fun searchCatalogBySongTitle(rawTitle: String) {
        selectTab(InternetRadioTab.CATALOG)
        searchCatalog(catalogFilterFlow.value.copy(query = rawTitle.trim()))
    }

    // ---- Song History ----

    fun deleteHistoryEntry(id: Long) = viewModelScope.launch {
        repository.deleteHistoryEntry(id)
    }

    fun clearHistory() = viewModelScope.launch {
        repository.clearHistory()
    }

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

    fun saveSchedule(schedule: RadioScheduleEntity) = viewModelScope.launch {
        scheduleCoordinator.upsertAndArm(schedule)
    }

    fun toggleScheduleEnabled(scheduleId: String, enabled: Boolean) = viewModelScope.launch {
        scheduleCoordinator.setEnabled(scheduleId, enabled)
    }

    fun deleteSchedule(scheduleId: String) = viewModelScope.launch {
        scheduleCoordinator.deleteSchedule(scheduleId)
    }

    fun saveAlarm(alarm: RadioAlarmEntity) = viewModelScope.launch {
        alarmCoordinator.upsertAndArm(alarm)
        refreshExactAlarmPermission()
    }

    fun toggleAlarmEnabled(alarmId: String, enabled: Boolean) = viewModelScope.launch {
        alarmCoordinator.setEnabled(alarmId, enabled)
        refreshExactAlarmPermission()
    }

    fun deleteAlarm(alarmId: String) = viewModelScope.launch {
        alarmCoordinator.deleteAlarm(alarmId)
    }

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
                initialTabName = initialTabName
            ) as T
        }
    }
}
