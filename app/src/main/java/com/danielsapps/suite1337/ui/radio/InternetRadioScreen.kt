package com.danielsapps.suite1337.ui.radio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.cast.UnifiedCastSessionController
import com.danielsapps.suite1337.core.radio.RadioBrowserStationDto
import com.danielsapps.suite1337.core.radio.RadioFaviconUriCodec
import com.danielsapps.suite1337.core.radio.RadioTopListKind
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.remote.dlna.DlnaCastSheet
import java.text.DateFormat
import java.util.Date

@Composable
fun InternetRadioScreen(
    viewModel: InternetRadioViewModel,
    remoteImageLoader: ImageLoader,
    dlnaCastController: DlnaCastSessionController,
    unifiedCastController: UnifiedCastSessionController,
    onOpenQueue: () -> Unit,
    onBack: (() -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showAddCustomDialog by remember { mutableStateOf(false) }
    var editingStation by remember { mutableStateOf<RadioStationEntity?>(null) }
    var dvrTargetStation by remember { mutableStateOf<RadioStationEntity?>(null) }
    var showAlarmDialog by remember { mutableStateOf(false) }
    var showScheduleDialog by remember { mutableStateOf(false) }
    var showQuickSettings by remember { mutableStateOf(false) }
    var showCastSheet by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importPlaylistFromUri(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { msg ->
            snackbarHostState.showSnackbar(msg.asString(context))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.radio_screen_title),
                onBack = onBack,
                actions = {
                    IconButton(onClick = { showCastSheet = true }) {
                        Icon(Icons.Rounded.Cast, contentDescription = stringResource(R.string.radio_action_cast_cd))
                    }
                    IconButton(onClick = { showQuickSettings = true }) {
                        Icon(Icons.Rounded.Settings, contentDescription = stringResource(R.string.radio_action_settings_cd))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            // Compact Wi-Fi vs Mobile data meter header
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(
                            R.string.radio_meter_wifi_cell,
                            ServiceQuotaMonitor.formatBytes(state.dataUsage.rolling24hWifiBytes),
                            ServiceQuotaMonitor.formatBytes(state.dataUsage.rolling24hCellularBytes)
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (state.audioSession.isLiveRadioStoppedForDataSave) {
                        StatusBadgeChip(text = stringResource(R.string.radio_status_data_saving_paused), maxLines = 1)
                    }
                }
            }

            PrimaryScrollableTabRow(selectedTabIndex = state.selectedTab.ordinal, edgePadding = 8.dp) {
                InternetRadioTab.entries.forEach { tab ->
                    val labelRes = when (tab) {
                        InternetRadioTab.FAVORITES -> R.string.radio_tab_favorites
                        InternetRadioTab.CATALOG -> R.string.radio_tab_catalog
                        InternetRadioTab.HISTORY -> R.string.radio_tab_history
                        InternetRadioTab.DVR_ALARMS -> R.string.radio_tab_dvr_alarms
                    }
                    Tab(
                        selected = state.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        text = { Text(stringResource(labelRes), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            when (state.selectedTab) {
                InternetRadioTab.FAVORITES -> FavoritesTabContent(
                    state = state,
                    remoteImageLoader = remoteImageLoader,
                    onSelectFolder = viewModel::selectFolder,
                    onPlay = viewModel::playStation,
                    onStop = viewModel::stopPlayback,
                    onToggleFav = viewModel::toggleFavorite,
                    onEdit = { editingStation = it },
                    onRecordDvr = { dvrTargetStation = it },
                    onDelete = viewModel::deleteStation,
                    onAddCustom = { showAddCustomDialog = true },
                    onImport = { importLauncher.launch(arrayOf("*/*")) },
                    showExportMenu = showExportMenu,
                    onToggleExportMenu = { showExportMenu = it },
                    onExportFormat = { fmt -> showExportMenu = false; viewModel.exportPlaylist(fmt) }
                )

                InternetRadioTab.CATALOG -> CatalogTabContent(
                    state = state,
                    remoteImageLoader = remoteImageLoader,
                    onLoadTop = viewModel::loadCatalogTopList,
                    onSearch = { q, cc, lang, tag, codec, append ->
                        viewModel.searchCatalog(
                            state.catalogFilter.copy(
                                query = q,
                                countryCode = cc,
                                language = lang,
                                tag = tag,
                                codec = codec
                            ),
                            append = append
                        )
                    },
                    onPlay = viewModel::playCatalogStation,
                    onSave = { viewModel.saveCatalogStation(it) },
                    onRecordDvr = { dto -> dvrTargetStation = dto.toEntity() }
                )

                InternetRadioTab.HISTORY -> HistoryTabContent(
                    state = state,
                    onCopy = { raw ->
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("RadioTrack", raw))
                        android.widget.Toast.makeText(
                            context,
                            resources.getString(R.string.radio_history_copied),
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    },
                    onSearch = viewModel::searchCatalogBySongTitle,
                    onDelete = viewModel::deleteHistoryEntry,
                    onClearAll = viewModel::clearHistory
                )

                InternetRadioTab.DVR_ALARMS -> DvrAndAlarmsTabContent(
                    state = state,
                    onStopDvr = viewModel::stopDvrRecording,
                    onChasePlay = viewModel::chasePlayDvr,
                    onOpenQueue = onOpenQueue,
                    onAddSchedule = { showScheduleDialog = true },
                    onToggleSchedule = viewModel::toggleScheduleEnabled,
                    onDeleteSchedule = viewModel::deleteSchedule,
                    onAddAlarm = { showAlarmDialog = true },
                    onToggleAlarm = viewModel::toggleAlarmEnabled,
                    onDeleteAlarm = viewModel::deleteAlarm,
                    onGrantExactAlarm = {
                        runCatching { context.startActivity(viewModel.alarmCoordinator.buildRequestExactAlarmIntent()) }
                    }
                )
            }
        }
    }

    if (showAddCustomDialog) {
        AddCustomStationDialog(
            onSave = { name, url, folder, fav -> viewModel.addCustomStation(name, url, folder, fav) },
            onDismiss = { showAddCustomDialog = false }
        )
    }
    editingStation?.let { st ->
        EditStationDialog(
            station = st,
            userEqPresets = state.audioSession.audioEffects.userPresets,
            onSave = { name, folder, eq -> viewModel.updateStationMeta(st, name, folder, eq) },
            onDismiss = { editingStation = null }
        )
    }
    dvrTargetStation?.let { st ->
        StartDvrSheet(
            station = st,
            onStart = { ext, mins, split -> viewModel.startDvrRecording(st, ext, mins, split) },
            onDismiss = { dvrTargetStation = null }
        )
    }
    if (showAlarmDialog) {
        RadioAlarmEditorDialog(
            stations = state.stations,
            onSave = viewModel::saveAlarm,
            onDismiss = { showAlarmDialog = false }
        )
    }
    if (showScheduleDialog) {
        RadioScheduleEditorDialog(
            stations = state.stations,
            onSave = viewModel::saveSchedule,
            onDismiss = { showScheduleDialog = false }
        )
    }
    if (showQuickSettings) {
        RadioQuickSettingsDialog(
            hideLogos = state.settings.radioHideStationLogos,
            pauseBehavior = state.settings.radioHeadsetPauseBehavior,
            onHideLogosChange = viewModel::setHideStationLogos,
            onPauseBehaviorChange = viewModel::setHeadsetPauseBehavior,
            onResetMeter = viewModel::resetDataMeter,
            onDismiss = { showQuickSettings = false }
        )
    }
    if (showCastSheet) {
        DlnaCastSheet(
            controller = dlnaCastController,
            unifiedController = unifiedCastController,
            mediaSpecProvider = { viewModel.buildActiveCastSpec() },
            onDismiss = { showCastSheet = false },
            onCastStartedPauseLocal = { viewModel.stopPlayback() }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FavoritesTabContent(
    state: InternetRadioUiState,
    remoteImageLoader: ImageLoader,
    onSelectFolder: (String) -> Unit,
    onPlay: (RadioStationEntity) -> Unit,
    onStop: () -> Unit,
    onToggleFav: (RadioStationEntity) -> Unit,
    onEdit: (RadioStationEntity) -> Unit,
    onRecordDvr: (RadioStationEntity) -> Unit,
    onDelete: (String) -> Unit,
    onAddCustom: () -> Unit,
    onImport: () -> Unit,
    showExportMenu: Boolean,
    onToggleExportMenu: (Boolean) -> Unit,
    onExportFormat: (String) -> Unit
) {
    val folders = remember(state.stations) {
        state.stations.map { it.folderName.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    val visibleStations = remember(state.stations, state.selectedFolder) {
        when (state.selectedFolder) {
            InternetRadioUiState.FOLDER_ALL -> state.stations
            InternetRadioUiState.FOLDER_FAVORITES -> state.stations.filter { it.isFavorite }
            InternetRadioUiState.FOLDER_UNFILED -> state.stations.filter { it.folderName.isBlank() }
            else -> state.stations.filter { it.folderName.equals(state.selectedFolder, ignoreCase = true) }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "actions") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onAddCustom, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.radio_action_add_custom))
                }
                OutlinedButton(onClick = onImport, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.FileUpload, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.radio_action_import_playlist))
                }
                OutlinedButton(onClick = { onToggleExportMenu(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.FileDownload, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.radio_action_export_playlist))
                    DropdownMenu(expanded = showExportMenu, onDismissRequest = { onToggleExportMenu(false) }) {
                        listOf("m3u8", "m3u", "pls", "xspf").forEach { fmt ->
                            DropdownMenuItem(text = { Text(".${fmt.uppercase()}") }, onClick = { onExportFormat(fmt) })
                        }
                    }
                }
            }
        }
        item(key = "folders") {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = state.selectedFolder == InternetRadioUiState.FOLDER_ALL,
                    onClick = { onSelectFolder(InternetRadioUiState.FOLDER_ALL) },
                    label = { Text(stringResource(R.string.radio_folder_all)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = state.selectedFolder == InternetRadioUiState.FOLDER_FAVORITES,
                    onClick = { onSelectFolder(InternetRadioUiState.FOLDER_FAVORITES) },
                    label = { Text(stringResource(R.string.radio_folder_favorites)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                folders.forEach { folder ->
                    FilterChip(
                        selected = state.selectedFolder == folder,
                        onClick = { onSelectFolder(folder) },
                        label = { Text(folder) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
        if (visibleStations.isEmpty()) {
            item(key = "empty") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.radio_favorites_empty_title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(R.string.radio_favorites_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            item(key = "count") {
                Text(
                    pluralStringResource(R.plurals.radio_stations_count, visibleStations.size, visibleStations.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(visibleStations, key = { it.stationId }) { st ->
                val isPlayingThis = state.audioSession.isLiveRadio &&
                    state.audioSession.activeRadioStationId == st.stationId &&
                    state.audioSession.isPlaying
                StationRowCard(
                    name = st.name,
                    subtitle = st.lastIcyTitle.ifBlank { listOfNotNull(st.country.takeIf { it.isNotBlank() }, st.folderName.takeIf { it.isNotBlank() }).joinToString(" • ") },
                    faviconUrl = st.faviconUrl,
                    codec = st.codec,
                    bitrateKbps = st.bitrateKbps,
                    isHls = st.isHls,
                    sourceBadge = when (st.sourceType) {
                        RadioStationEntity.SOURCE_SUBSONIC -> stringResource(R.string.radio_source_subsonic_badge)
                        RadioStationEntity.SOURCE_CUSTOM -> stringResource(R.string.radio_source_custom_badge)
                        else -> null
                    },
                    hideLogos = state.settings.radioHideStationLogos,
                    remoteImageLoader = remoteImageLoader,
                    isPlaying = isPlayingThis,
                    onPlayStop = { if (isPlayingThis) onStop() else onPlay(st) },
                    onRecord = { onRecordDvr(st) },
                    trailing = {
                        IconButton(onClick = { onToggleFav(st) }) {
                            Icon(
                                if (st.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = stringResource(R.string.radio_action_favorite_cd)
                            )
                        }
                        IconButton(onClick = { onEdit(st) }) {
                            Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.radio_action_edit_cd))
                        }
                        if (st.sourceType != RadioStationEntity.SOURCE_SUBSONIC) {
                            IconButton(onClick = { onDelete(st.stationId) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                            }
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogTabContent(
    state: InternetRadioUiState,
    remoteImageLoader: ImageLoader,
    onLoadTop: (RadioTopListKind) -> Unit,
    onSearch: (q: String, countryCode: String, lang: String, tag: String, codec: String, append: Boolean) -> Unit,
    onPlay: (RadioBrowserStationDto) -> Unit,
    onSave: (RadioBrowserStationDto) -> Unit,
    onRecordDvr: (RadioBrowserStationDto) -> Unit
) {
    var searchField by remember { mutableStateOf(TextFieldValue(state.catalogFilter.query)) }
    val savedIds = remember(state.stations) { state.stations.mapTo(HashSet()) { it.stationUuid } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "search") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = searchField,
                    onValueChange = { searchField = it },
                    placeholder = { Text(stringResource(R.string.radio_catalog_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        onSearch(
                            searchField.text,
                            state.catalogFilter.countryCode,
                            state.catalogFilter.language,
                            state.catalogFilter.tag,
                            state.catalogFilter.codec,
                            false
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.radio_action_search_title)) }
            }
        }
        item(key = "toplists") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = state.catalogTopList == RadioTopListKind.TOP_VOTE && state.catalogFilter.query.isBlank(),
                    onClick = { searchField = TextFieldValue(""); onLoadTop(RadioTopListKind.TOP_VOTE) },
                    label = { Text(stringResource(R.string.radio_catalog_top_votes)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = state.catalogTopList == RadioTopListKind.TOP_CLICK && state.catalogFilter.query.isBlank(),
                    onClick = { searchField = TextFieldValue(""); onLoadTop(RadioTopListKind.TOP_CLICK) },
                    label = { Text(stringResource(R.string.radio_catalog_top_clicks)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                FilterChip(
                    selected = state.catalogTopList == RadioTopListKind.LAST_CHANGE && state.catalogFilter.query.isBlank(),
                    onClick = { searchField = TextFieldValue(""); onLoadTop(RadioTopListKind.LAST_CHANGE) },
                    label = { Text(stringResource(R.string.radio_catalog_trending)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        item(key = "codecs") {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("", "MP3", "AAC", "OGG", "OPUS", "FLAC").forEach { codec ->
                    FilterChip(
                        selected = state.catalogFilter.codec.equals(codec, ignoreCase = true),
                        onClick = {
                            onSearch(searchField.text, state.catalogFilter.countryCode, state.catalogFilter.language, state.catalogFilter.tag, codec, false)
                        },
                        label = { Text(codec.ifBlank { stringResource(R.string.radio_catalog_filter_any) }) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
        if (state.catalogLoading && state.catalogResults.isEmpty()) {
            item(key = "loading") {
                Row(modifier = Modifier.fillMaxWidth().padding(20.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.radio_catalog_loading))
                }
            }
        } else if (state.catalogError != null && state.catalogResults.isEmpty()) {
            item(key = "err") {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(state.catalogError, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { onLoadTop(state.catalogTopList) }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.radio_catalog_retry))
                    }
                }
            }
        } else if (state.catalogResults.isEmpty()) {
            item(key = "empty") { Text(stringResource(R.string.radio_catalog_empty), modifier = Modifier.padding(16.dp)) }
        } else {
            items(state.catalogResults, key = { it.stationUuid.ifBlank { it.url } }) { dto ->
                val saved = dto.stationUuid.isNotBlank() && dto.stationUuid in savedIds
                StationRowCard(
                    name = dto.name,
                    subtitle = listOfNotNull(dto.country.takeIf { it.isNotBlank() }, dto.tags.takeIf { it.isNotBlank() }).joinToString(" • "),
                    faviconUrl = dto.favicon,
                    codec = dto.codec.uppercase(),
                    bitrateKbps = dto.bitrate,
                    isHls = dto.hls,
                    sourceBadge = stringResource(R.string.radio_source_catalog_badge),
                    hideLogos = state.settings.radioHideStationLogos,
                    remoteImageLoader = remoteImageLoader,
                    isPlaying = false,
                    onPlayStop = { onPlay(dto) },
                    onRecord = { onRecordDvr(dto) },
                    trailing = {
                        TextButton(onClick = { onSave(dto) }, enabled = !saved, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(if (saved) R.string.radio_action_saved else R.string.radio_action_save))
                        }
                    }
                )
            }
            item(key = "load_more") {
                OutlinedButton(
                    onClick = {
                        onSearch(searchField.text, state.catalogFilter.countryCode, state.catalogFilter.language, state.catalogFilter.tag, state.catalogFilter.codec, true)
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.radio_catalog_load_more)) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StationRowCard(
    name: String,
    subtitle: String,
    faviconUrl: String,
    codec: String,
    bitrateKbps: Int,
    isHls: Boolean,
    sourceBadge: String?,
    hideLogos: Boolean,
    remoteImageLoader: ImageLoader,
    isPlaying: Boolean,
    onPlayStop: () -> Unit,
    onRecord: () -> Unit,
    trailing: @Composable () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val wrappedFav = remember(faviconUrl) { RadioFaviconUriCodec.wrap(faviconUrl) }
                if (!hideLogos && wrappedFav.isNotBlank()) {
                    AsyncImage(
                        model = wrappedFav,
                        imageLoader = remoteImageLoader,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(44.dp)
                    )
                } else {
                    Icon(Icons.Rounded.Radio, contentDescription = null, modifier = Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (subtitle.isNotBlank()) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (codec.isNotBlank() && bitrateKbps > 0) {
                    StatusBadgeChip(text = stringResource(R.string.radio_bitrate_codec_badge, codec, bitrateKbps), maxLines = 1)
                } else if (codec.isNotBlank()) {
                    StatusBadgeChip(text = codec, maxLines = 1)
                }
                if (isHls) StatusBadgeChip(text = stringResource(R.string.radio_hls_badge), maxLines = 1)
                if (!sourceBadge.isNullOrBlank()) StatusBadgeChip(text = sourceBadge, maxLines = 1)
            }
            FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = onPlayStop, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(if (isPlaying) R.string.radio_action_stop else R.string.radio_action_play))
                }
                OutlinedButton(onClick = onRecord, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.FiberManualRecord, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.radio_action_record))
                }
                trailing()
            }
        }
    }
}

@Composable
private fun HistoryTabContent(
    state: InternetRadioUiState,
    onCopy: (String) -> Unit,
    onSearch: (String) -> Unit,
    onDelete: (Long) -> Unit,
    onClearAll: () -> Unit
) {
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (state.songHistory.isNotEmpty()) {
            item(key = "header") {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(pluralStringResource(R.plurals.radio_history_tracks_count, state.songHistory.size, state.songHistory.size), style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = onClearAll, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.radio_history_clear_btn))
                    }
                }
            }
        }
        if (state.songHistory.isEmpty()) {
            item(key = "empty") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.radio_history_empty_title), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.radio_history_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            items(state.songHistory, key = { it.id }) { entry ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entry.rawStreamTitle, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("${entry.stationName} • ${dateFmt.format(Date(entry.loggedAtMs))}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { onCopy(entry.rawStreamTitle) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.radio_action_copy_title))
                            }
                            TextButton(onClick = { onSearch(entry.title.ifBlank { entry.rawStreamTitle }) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.radio_action_search_title))
                            }
                            IconButton(onClick = { onDelete(entry.id) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DvrAndAlarmsTabContent(
    state: InternetRadioUiState,
    onStopDvr: (String) -> Unit,
    onChasePlay: (jobId: String, stationName: String) -> Unit,
    onOpenQueue: () -> Unit,
    onAddSchedule: () -> Unit,
    onToggleSchedule: (String, Boolean) -> Unit,
    onDeleteSchedule: (String) -> Unit,
    onAddAlarm: () -> Unit,
    onToggleAlarm: (String, Boolean) -> Unit,
    onDeleteAlarm: (String) -> Unit,
    onGrantExactAlarm: () -> Unit
) {
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "dvr_hdr") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.radio_dvr_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = onOpenQueue, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.radio_action_open_queue))
                }
            }
        }
        if (state.activeDvrSessions.isEmpty()) {
            item(key = "dvr_empty") { Text(stringResource(R.string.radio_dvr_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(state.activeDvrSessions, key = { it.jobId }) { dvr ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(R.string.radio_dvr_active_banner, dvr.stationName, ServiceQuotaMonitor.formatBytes(dvr.capturedBytes)),
                            style = MaterialTheme.typography.titleSmall
                        )
                        if (dvr.currentTrackTitle.isNotBlank()) {
                            Text(dvr.currentTrackTitle, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (dvr.trackSplits > 0) {
                            Text(pluralStringResource(R.plurals.radio_dvr_splits_count, dvr.trackSplits, dvr.trackSplits), style = MaterialTheme.typography.labelSmall)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!dvr.stagingFilePath.isNullOrBlank()) {
                                OutlinedButton(onClick = { onChasePlay(dvr.jobId, dvr.stationName) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                    Text(stringResource(R.string.radio_action_chase_play))
                                }
                            }
                            Button(onClick = { onStopDvr(dvr.jobId) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Stop, contentDescription = null)
                                Text(stringResource(R.string.radio_action_stop))
                            }
                        }
                    }
                }
            }
        }

        item(key = "sched_hdr") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.radio_schedules_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onAddSchedule, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Add, contentDescription = null)
                    Text(stringResource(R.string.radio_schedule_add_btn))
                }
            }
        }
        if (state.schedules.isEmpty()) {
            item(key = "sched_empty") { Text(stringResource(R.string.radio_schedule_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(state.schedules, key = { it.scheduleId }) { sched ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sched.label.ifBlank { sched.stationName }, style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (sched.recurrenceKind == RadioScheduleEntity.RECURRENCE_ONCE_DATE) {
                                    stringResource(R.string.radio_schedule_summary_once, dateFmt.format(Date(sched.specificEpochMs)), sched.durationMinutes)
                                } else {
                                    stringResource(R.string.radio_schedule_summary_repeat, formatDaysMask(sched.repeatDaysMask), sched.hourOfDay, sched.minute, sched.durationMinutes)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SuiteSwitch(checked = sched.isEnabled, onCheckedChange = { onToggleSchedule(sched.scheduleId, it) })
                        IconButton(onClick = { onDeleteSchedule(sched.scheduleId) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                        }
                    }
                }
            }
        }

        item(key = "alarm_hdr") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.radio_alarms_section_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onAddAlarm, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Alarm, contentDescription = null)
                    Text(stringResource(R.string.radio_alarm_add_btn))
                }
            }
        }
        if (!state.canScheduleExactAlarms) {
            item(key = "exact_perm") {
                Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.radio_alarm_exact_perm_banner), style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(onClick = onGrantExactAlarm, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.radio_alarm_exact_perm_btn))
                        }
                    }
                }
            }
        }
        if (state.alarms.isEmpty()) {
            item(key = "alarm_empty") { Text(stringResource(R.string.radio_alarm_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        } else {
            items(state.alarms, key = { it.alarmId }) { alarm ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(String.format("%02d:%02d — %s", alarm.hourOfDay, alarm.minute, alarm.label.ifBlank { alarm.stationName }), style = MaterialTheme.typography.titleSmall)
                            Text(formatDaysMask(alarm.repeatDaysMask), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        SuiteSwitch(checked = alarm.isEnabled, onCheckedChange = { onToggleAlarm(alarm.alarmId, it) })
                        IconButton(onClick = { onDeleteAlarm(alarm.alarmId) }) {
                            Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.radio_action_delete_cd))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun formatDaysMask(mask: Int): String = when (mask) {
    0 -> stringResource(R.string.radio_day_once)
    RadioAlarmEntity.ALL_DAYS_MASK -> stringResource(R.string.radio_day_daily)
    else -> buildList {
        if ((mask and RadioAlarmEntity.DAY_SUN) != 0) add(stringResource(R.string.radio_day_sun))
        if ((mask and RadioAlarmEntity.DAY_MON) != 0) add(stringResource(R.string.radio_day_mon))
        if ((mask and RadioAlarmEntity.DAY_TUE) != 0) add(stringResource(R.string.radio_day_tue))
        if ((mask and RadioAlarmEntity.DAY_WED) != 0) add(stringResource(R.string.radio_day_wed))
        if ((mask and RadioAlarmEntity.DAY_THU) != 0) add(stringResource(R.string.radio_day_thu))
        if ((mask and RadioAlarmEntity.DAY_FRI) != 0) add(stringResource(R.string.radio_day_fri))
        if ((mask and RadioAlarmEntity.DAY_SAT) != 0) add(stringResource(R.string.radio_day_sat))
    }.joinToString(" ")
}
