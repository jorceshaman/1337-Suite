package com.danielsapps.suite1337.ui.radio

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.radio.RadioBrowserStationDto
import com.danielsapps.suite1337.core.radio.RadioFaviconUriCodec
import com.danielsapps.suite1337.core.radio.RadioSearchFilter
import com.danielsapps.suite1337.core.radio.RadioSortOption
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.data.local.RadioAlarmEntity
import com.danielsapps.suite1337.data.local.RadioScheduleEntity
import com.danielsapps.suite1337.data.local.RadioStationEntity
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RadioSearchAndFilterBar(
    searchField: TextFieldValue,
    onSearchFieldChange: (TextFieldValue) -> Unit,
    filter: RadioSearchFilter,
    sortOption: RadioSortOption,
    sortOptions: List<RadioSortOption>,
    localeCountryCode: String,
    onSelectSort: (RadioSortOption) -> Unit,
    onOpenFilters: (RadioFilterSheetFocus) -> Unit,
    onToggleMyCountry: () -> Unit,
    onUpdateFilter: (RadioSearchFilter) -> Unit
) {
    var sortMenuOpen by remember { mutableStateOf(false) }
    val cleanLocaleCc = remember(localeCountryCode) { localeCountryCode.trim().uppercase(Locale.US) }
    val isMyCountrySelected = cleanLocaleCc.length == 2 && filter.countryCode.equals(cleanLocaleCc, ignoreCase = true)
    val activeCount = filter.activeFilterCount

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchField,
                onValueChange = onSearchFieldChange,
                placeholder = { Text(stringResource(R.string.radio_catalog_search_hint)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = if (searchField.text.isNotEmpty()) {
                    {
                        IconButton(onClick = { onSearchFieldChange(TextFieldValue("")) }) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.radio_filter_clear_all))
                        }
                    }
                } else null,
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                OutlinedButton(
                    onClick = { sortMenuOpen = true },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(sortOption.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                    sortOptions.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(stringResource(option.labelRes)) },
                            onClick = {
                                sortMenuOpen = false
                                onSelectSort(option)
                            }
                        )
                    }
                }
            }

            FilterChip(
                selected = activeCount > 0,
                onClick = { onOpenFilters(RadioFilterSheetFocus.ALL) },
                leadingIcon = { Icon(Icons.Rounded.FilterList, contentDescription = null, modifier = Modifier.size(18.dp)) },
                label = {
                    Text(
                        if (activeCount > 0) stringResource(R.string.radio_filter_btn_count, activeCount)
                        else stringResource(R.string.radio_filter_btn)
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp)
            )

            if (cleanLocaleCc.length == 2) {
                FilterChip(
                    selected = isMyCountrySelected,
                    onClick = onToggleMyCountry,
                    label = { Text(stringResource(R.string.radio_filter_my_country)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            FilterChip(
                selected = filter.countryCode.isNotBlank() && !isMyCountrySelected,
                onClick = { onOpenFilters(RadioFilterSheetFocus.COUNTRY) },
                label = { Text(stringResource(R.string.radio_filter_country_ellipsis)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = filter.normalizedTags.isNotEmpty(),
                onClick = { onOpenFilters(RadioFilterSheetFocus.GENRE_TAGS) },
                label = { Text(stringResource(R.string.radio_filter_genre_ellipsis)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }

        if (filter.hasAnyFacetFilter) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (filter.countryCode.isNotBlank()) {
                    RemovableFilterChip(
                        label = filter.countryName.ifBlank { filter.countryCode.uppercase(Locale.US) },
                        onRemove = { onUpdateFilter(filter.copy(countryCode = "", countryName = "", stateRegion = "")) }
                    )
                }
                if (filter.stateRegion.isNotBlank()) {
                    RemovableFilterChip(
                        label = filter.stateRegion,
                        onRemove = { onUpdateFilter(filter.copy(stateRegion = "")) }
                    )
                }
                filter.normalizedTags.forEach { tag ->
                    RemovableFilterChip(
                        label = tag,
                        onRemove = {
                            onUpdateFilter(filter.copy(tag = "", tagList = filter.normalizedTags.filterNot { it == tag }))
                        }
                    )
                }
                if (filter.language.isNotBlank()) {
                    RemovableFilterChip(
                        label = filter.language,
                        onRemove = { onUpdateFilter(filter.copy(language = "")) }
                    )
                }
                if (filter.codec.isNotBlank()) {
                    RemovableFilterChip(
                        label = filter.codec,
                        onRemove = { onUpdateFilter(filter.copy(codec = "")) }
                    )
                }
                if (filter.bitrateMinKbps > 0) {
                    RemovableFilterChip(
                        label = stringResource(R.string.radio_filter_active_bitrate, filter.bitrateMinKbps),
                        onRemove = { onUpdateFilter(filter.copy(bitrateMinKbps = 0)) }
                    )
                }
                if (filter.httpsOnly) {
                    RemovableFilterChip(
                        label = stringResource(R.string.radio_filter_active_https),
                        onRemove = { onUpdateFilter(filter.copy(httpsOnly = false)) }
                    )
                }
                TextButton(
                    onClick = { onUpdateFilter(filter.clearFacetsOnly()) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.radio_filter_clear_all))
                }
            }
        }
    }
}

@Composable
private fun RemovableFilterChip(label: String, onRemove: () -> Unit) {
    InputChip(
        selected = true,
        onClick = onRemove,
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp)) },
        modifier = Modifier.heightIn(min = 48.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FavoritesTabContent(
    state: InternetRadioUiState,
    remoteImageLoader: ImageLoader,
    onSelectFolder: (String) -> Unit,
    onLocalQueryChanged: (String) -> Unit,
    onSelectLocalSort: (RadioSortOption) -> Unit,
    onUpdateLocalFilter: (RadioSearchFilter) -> Unit,
    onToggleMyCountry: () -> Unit,
    onOpenFilters: (RadioFilterSheetFocus) -> Unit,
    onPlay: (RadioStationEntity) -> Unit,
    onStop: () -> Unit,
    onToggleFav: (RadioStationEntity) -> Unit,
    onSetRating: (RadioStationEntity, Int) -> Unit,
    onUpvote: (RadioStationEntity) -> Unit,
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
    var searchField by remember { mutableStateOf(TextFieldValue(state.localFilter.query)) }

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
        item(key = "filter_bar") {
            RadioSearchAndFilterBar(
                searchField = searchField,
                onSearchFieldChange = {
                    searchField = it
                    onLocalQueryChanged(it.text)
                },
                filter = state.localFilter,
                sortOption = state.localSortOption,
                sortOptions = RadioSortOption.LOCAL_OPTIONS,
                localeCountryCode = state.localeCountryCode,
                onSelectSort = onSelectLocalSort,
                onOpenFilters = onOpenFilters,
                onToggleMyCountry = onToggleMyCountry,
                onUpdateFilter = onUpdateLocalFilter
            )
        }
        if (state.stations.isEmpty()) {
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
        } else if (state.filteredLocalStations.isEmpty()) {
            item(key = "no_matches") {
                Text(
                    stringResource(R.string.radio_favorites_no_matches),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            item(key = "count") {
                Text(
                    pluralStringResource(R.plurals.radio_stations_count, state.filteredLocalStations.size, state.filteredLocalStations.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(state.filteredLocalStations, key = { it.stationId }) { st ->
                val isPlayingThis = state.audioSession.isLiveRadio &&
                    state.audioSession.activeRadioStationId == st.stationId &&
                    state.audioSession.isPlaying
                StationRowCard(
                    name = st.name,
                    subtitle = st.lastIcyTitle.ifBlank {
                        listOfNotNull(
                            st.country.takeIf { it.isNotBlank() },
                            st.stateRegion.takeIf { it.isNotBlank() },
                            st.folderName.takeIf { it.isNotBlank() }
                        ).joinToString(" • ")
                    },
                    faviconUrl = st.faviconUrl,
                    codec = st.codec,
                    bitrateKbps = st.bitrateKbps,
                    isHls = st.isHls,
                    votes = st.votes,
                    clicks = st.clickCount,
                    localPlayCount = st.localPlayCount,
                    userRating = st.userRating,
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
                    onUpvote = if (st.stationUuid.isNotBlank()) ({ onUpvote(st) }) else null,
                    onSetRating = { stars -> onSetRating(st, stars) },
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

@Composable
internal fun CatalogTabContent(
    state: InternetRadioUiState,
    remoteImageLoader: ImageLoader,
    onQueryChanged: (String) -> Unit,
    onSelectSort: (RadioSortOption) -> Unit,
    onUpdateFilter: (RadioSearchFilter) -> Unit,
    onToggleMyCountry: () -> Unit,
    onOpenFilters: (RadioFilterSheetFocus) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (RadioBrowserStationDto) -> Unit,
    onSave: (RadioBrowserStationDto) -> Unit,
    onUpvote: (RadioBrowserStationDto) -> Unit,
    onSetRating: (RadioBrowserStationDto, Int) -> Unit,
    onRecordDvr: (RadioBrowserStationDto) -> Unit
) {
    var searchField by remember { mutableStateOf(TextFieldValue(state.catalogFilter.query)) }
    val savedByUuid = remember(state.stations) { state.stations.associateBy { it.stationUuid } }
    val listState = rememberLazyListState()

    val nearEnd by remember(state.catalogResults.size, state.catalogHasMore) {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            state.catalogHasMore && total > 0 && lastVisible >= total - 5
        }
    }
    LaunchedEffect(nearEnd, state.catalogLoading, state.catalogLoadingMore) {
        if (nearEnd && !state.catalogLoading && !state.catalogLoadingMore) {
            onLoadMore()
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "filter_bar") {
            RadioSearchAndFilterBar(
                searchField = searchField,
                onSearchFieldChange = {
                    searchField = it
                    onQueryChanged(it.text)
                },
                filter = state.catalogFilter,
                sortOption = state.catalogSortOption,
                sortOptions = RadioSortOption.CATALOG_OPTIONS,
                localeCountryCode = state.localeCountryCode,
                onSelectSort = onSelectSort,
                onOpenFilters = onOpenFilters,
                onToggleMyCountry = onToggleMyCountry,
                onUpdateFilter = onUpdateFilter
            )
        }
        if (state.catalogLoading && state.catalogResults.isEmpty()) {
            item(key = "loading") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.radio_catalog_loading))
                }
            }
        } else if (state.catalogError != null && state.catalogResults.isEmpty()) {
            item(key = "err") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(state.catalogError, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.radio_catalog_retry))
                    }
                }
            }
        } else if (state.catalogResults.isEmpty()) {
            item(key = "empty") { Text(stringResource(R.string.radio_catalog_empty), modifier = Modifier.padding(16.dp)) }
        } else {
            items(state.catalogResults, key = { it.stationUuid.ifBlank { it.url } }) { dto ->
                val savedEntity = dto.stationUuid.takeIf { it.isNotBlank() }?.let { savedByUuid[it] }
                StationRowCard(
                    name = dto.name,
                    subtitle = listOfNotNull(
                        dto.country.takeIf { it.isNotBlank() },
                        dto.state.takeIf { it.isNotBlank() },
                        dto.tags.takeIf { it.isNotBlank() }
                    ).joinToString(" • "),
                    faviconUrl = dto.favicon,
                    codec = dto.codec.uppercase(Locale.US),
                    bitrateKbps = dto.bitrate,
                    isHls = dto.hls,
                    votes = dto.votes,
                    clicks = dto.clickCount,
                    localPlayCount = savedEntity?.localPlayCount ?: 0,
                    userRating = savedEntity?.userRating ?: 0,
                    sourceBadge = stringResource(R.string.radio_source_catalog_badge),
                    hideLogos = state.settings.radioHideStationLogos,
                    remoteImageLoader = remoteImageLoader,
                    isPlaying = false,
                    onPlayStop = { onPlay(dto) },
                    onRecord = { onRecordDvr(dto) },
                    onUpvote = if (dto.stationUuid.isNotBlank()) ({ onUpvote(dto) }) else null,
                    onSetRating = { stars -> onSetRating(dto, stars) },
                    trailing = {
                        TextButton(
                            onClick = { onSave(dto) },
                            enabled = savedEntity == null,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(if (savedEntity != null) R.string.radio_action_saved else R.string.radio_action_save))
                        }
                    }
                )
            }
            item(key = "pagination_footer") {
                when {
                    state.catalogLoadingMore -> Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.radio_catalog_loading_more))
                    }
                    state.catalogHasMore -> OutlinedButton(
                        onClick = onLoadMore,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text(stringResource(R.string.radio_catalog_load_more)) }
                    else -> Text(
                        stringResource(R.string.radio_catalog_end_of_list),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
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
    votes: Int,
    clicks: Int,
    localPlayCount: Int,
    userRating: Int,
    sourceBadge: String?,
    hideLogos: Boolean,
    remoteImageLoader: ImageLoader,
    isPlaying: Boolean,
    onPlayStop: () -> Unit,
    onRecord: () -> Unit,
    onUpvote: (() -> Unit)?,
    onSetRating: (Int) -> Unit,
    trailing: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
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
                if (votes > 0) StatusBadgeChip(text = stringResource(R.string.radio_badge_votes, votes), maxLines = 1)
                if (clicks > 0) StatusBadgeChip(text = stringResource(R.string.radio_badge_clicks, clicks), maxLines = 1)
                if (localPlayCount > 0) StatusBadgeChip(text = stringResource(R.string.radio_badge_plays, localPlayCount), maxLines = 1)
                if (!sourceBadge.isNullOrBlank()) StatusBadgeChip(text = sourceBadge, maxLines = 1)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                (1..5).forEach { star ->
                    IconButton(onClick = { onSetRating(star) }) {
                        Icon(
                            imageVector = if (userRating >= star) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = stringResource(R.string.radio_rate_star_cd, star),
                            tint = if (userRating >= star) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (onUpvote != null) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onUpvote, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.ThumbUp, contentDescription = stringResource(R.string.radio_action_upvote_cd), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.radio_action_upvote))
                    }
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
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
