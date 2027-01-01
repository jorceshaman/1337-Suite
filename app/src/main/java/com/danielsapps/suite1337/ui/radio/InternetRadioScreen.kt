package com.danielsapps.suite1337.ui.radio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.ImageLoader
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.cast.UnifiedCastSessionController
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.music.booster.VolumeBoosterQuickChip
import com.danielsapps.suite1337.ui.remote.dlna.DlnaCastSheet

@Composable
fun InternetRadioScreen(
    viewModel: InternetRadioViewModel,
    remoteImageLoader: ImageLoader,
    dlnaCastController: DlnaCastSessionController,
    unifiedCastController: UnifiedCastSessionController,
    onOpenQueue: () -> Unit,
    onOpenVolumeBooster: (() -> Unit)? = null,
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
    var filterSheetFocus by remember { mutableStateOf<RadioFilterSheetFocus?>(null) }
    var filterSheetIsLocal by remember { mutableStateOf(false) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) viewModel.importPlaylistFromUri(uri)
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { msg ->
            snackbarHostState.showSnackbar(msg.asString(context))
        }
    }

    val showBoosterChip = onOpenVolumeBooster != null && state.settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.radio_screen_title),
                onBack = onBack,
                actions = {
                    if (showBoosterChip) {
                        VolumeBoosterQuickChip(
                            boostPercent = state.volumeBoostPercent,
                            onClick = onOpenVolumeBooster!!,
                            modifier = Modifier.padding(end = 4.dp)
                        )
                    }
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
                    onLocalQueryChanged = viewModel::onLocalQueryChanged,
                    onSelectLocalSort = viewModel::selectLocalSort,
                    onUpdateLocalFilter = viewModel::applyLocalFilter,
                    onToggleMyCountry = { viewModel.toggleMyCountryFilter(isLocalTab = true) },
                    onOpenFilters = { focus ->
                        viewModel.ensureFacetsLoaded()
                        filterSheetIsLocal = true
                        filterSheetFocus = focus
                    },
                    onPlay = viewModel::playStation,
                    onStop = viewModel::stopPlayback,
                    onToggleFav = viewModel::toggleFavorite,
                    onSetRating = viewModel::setStationRating,
                    onUpvote = { st -> viewModel.upvoteStation(st.stationUuid, st.name, st) },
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
                    onQueryChanged = viewModel::onCatalogQueryChanged,
                    onSelectSort = viewModel::selectCatalogSort,
                    onUpdateFilter = viewModel::applyCatalogFilter,
                    onToggleMyCountry = { viewModel.toggleMyCountryFilter(isLocalTab = false) },
                    onOpenFilters = { focus ->
                        viewModel.ensureFacetsLoaded()
                        filterSheetIsLocal = false
                        filterSheetFocus = focus
                    },
                    onLoadMore = viewModel::loadMoreCatalog,
                    onRetry = { viewModel.applyCatalogFilter(state.catalogFilter) },
                    onPlay = viewModel::playCatalogStation,
                    onSave = { viewModel.saveCatalogStation(it) },
                    onUpvote = { dto -> viewModel.upvoteStation(dto.stationUuid, dto.name, dto.toEntity()) },
                    onSetRating = { dto, stars -> viewModel.setStationRating(dto.toEntity(), stars) },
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

    filterSheetFocus?.let { focus ->
        RadioFilterSheet(
            initialFilter = if (filterSheetIsLocal) state.localFilter else state.catalogFilter,
            focus = focus,
            localeCountryCode = state.localeCountryCode,
            countries = state.countries,
            statesForCountry = state.statesForCountry,
            statesLoading = state.statesLoading,
            tags = state.tags,
            tagAutocompleteResults = state.tagAutocompleteResults,
            languages = state.languages,
            codecs = state.codecs,
            showHideBrokenToggle = !filterSheetIsLocal,
            onCountrySelectedForStates = viewModel::loadStatesForCountry,
            onTagPrefixChanged = viewModel::onTagPrefixChanged,
            onApply = { updated ->
                if (filterSheetIsLocal) viewModel.applyLocalFilter(updated)
                else viewModel.applyCatalogFilter(updated)
            },
            onDismiss = { filterSheetFocus = null }
        )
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
