package com.danielsapps.suite1337.ui.gallery

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.LocationCluster
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.gallery.places.MapLibrePlacesMapView
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme
import java.util.Locale
import kotlin.collections.orEmpty
import kotlin.math.roundToInt

@Composable
fun PlacesScreen(
    viewModel: PlacesViewModel,
    onOpenViewer: (bucketId: String, itemId: String) -> Unit,
    onComparePhotos: ((List<Uri>) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val trackPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = queryDocumentName(context, uri)
            viewModel.importTrackOverlay(uri, name)
        }
    }
    val pmtilesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = queryDocumentName(context, uri)
            viewModel.importPmtilesArchive(uri, name)
        }
    }

    PlacesScreenContent(
        state = state,
        onRefresh = viewModel::refreshPlaces,
        onSetViewMode = viewModel::setViewMode,
        onOpenCluster = viewModel::openCluster,
        onCloseCluster = viewModel::closeCluster,
        onToggleGeotagMode = viewModel::toggleGeotagMode,
        onSelectGeotagCandidate = viewModel::selectGeotagCandidate,
        onGeotagAt = viewModel::geotagItemAt,
        onImportTrack = { trackPicker.launch(arrayOf("*/*")) },
        onBatchGeotagFromTrack = viewModel::batchGeotagFromActiveTrack,
        onImportPmtiles = { pmtilesPicker.launch(arrayOf("*/*")) },
        onSelectPmtiles = viewModel::selectPmtilesArchive,
        onDismissStatus = viewModel::clearStatusMessage,
        onItemClick = { item ->
            if (state.selectedItemIds.isNotEmpty()) {
                viewModel.toggleSelectItem(item.id)
            } else {
                val activeCluster = state.activeCluster
                if (activeCluster != null && activeCluster.items.isNotEmpty()) {
                    val session = com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge.createCustomCollectionSession(
                        sourceScopeKey = "gallery:places:cluster:${activeCluster.id}",
                        items = activeCluster.items,
                        tappedItemUri = item.uri.toString(),
                        tappedItemId = item.id,
                        sortOption = state.sortOption
                    )
                    onOpenViewer(session.sessionKey, item.id)
                } else {
                    onOpenViewer(item.bucketId, item.id)
                }
            }
        },
        onItemLongClick = { item ->
            viewModel.toggleSelectItem(item.id)
        },
        onClearSelection = viewModel::clearSelection,
        onCompareSelected = onComparePhotos?.let { compare ->
            {
                val activeItems = state.activeCluster?.items.orEmpty()
                val photos = activeItems
                    .filter { it.id in state.selectedItemIds && !it.isVideo && !it.isAudio }
                    .map { it.uri }
                if (photos.size in 2..4) {
                    viewModel.clearSelection()
                    compare(photos)
                }
            }
        },
        onBack = {
            if (state.activeCluster != null) {
                viewModel.closeCluster()
            } else {
                onBack()
            }
        }
    )
}

private fun queryDocumentName(context: android.content.Context, uri: Uri): String? =
    runCatching {
        context.contentResolver.query(
            uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun PlacesScreenContent(
    state: PlacesUiState,
    onRefresh: () -> Unit,
    onOpenCluster: (String) -> Unit,
    onCloseCluster: () -> Unit,
    onItemClick: (GalleryMediaItem) -> Unit,
    onItemLongClick: (GalleryMediaItem) -> Unit,
    onClearSelection: () -> Unit,
    onCompareSelected: (() -> Unit)? = null,
    onBack: () -> Unit,
    onSetViewMode: (PlacesViewMode) -> Unit = {},
    onToggleGeotagMode: () -> Unit = {},
    onSelectGeotagCandidate: (GalleryMediaItem) -> Unit = {},
    onGeotagAt: (GalleryMediaItem, Double, Double) -> Unit = { _, _, _ -> },
    onImportTrack: () -> Unit = {},
    onBatchGeotagFromTrack: () -> Unit = {},
    onImportPmtiles: () -> Unit = {},
    onSelectPmtiles: (String?) -> Unit = {},
    onDismissStatus: () -> Unit = {}
) {
    val activeCluster = state.activeCluster
    val isSelectionMode = state.selectedItemIds.isNotEmpty()
    val snackbarHostState = remember { SnackbarHostState() }
    var mapCenterLat by remember { mutableStateOf(20.0) }
    var mapCenterLon by remember { mutableStateOf(0.0) }
    var mapRootOrigin by remember { mutableStateOf(Offset.Zero) }
    var mapProjector by remember { mutableStateOf<((Float, Float) -> Pair<Double, Double>?)?>(null) }
    var draggedItem by remember { mutableStateOf<GalleryMediaItem?>(null) }
    var dragPointerInRoot by remember { mutableStateOf(Offset.Zero) }
    val selectedPhotosCount = remember(activeCluster, state.selectedItemIds) {
        activeCluster?.items?.count {
            it.id in state.selectedItemIds && !it.isVideo && !it.isAudio
        } ?: 0
    }
    val statusMsg = state.statusMessage?.asString()
    LaunchedEffect(statusMsg) {
        if (!statusMsg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(statusMsg)
            onDismissStatus()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = when {
                    isSelectionMode -> pluralStringResource(
                        R.plurals.gallery_selected_count,
                        state.selectedItemIds.size,
                        state.selectedItemIds.size
                    )
                    activeCluster != null -> activeCluster.displayLabel
                    else -> stringResource(R.string.drawer_item_gallery_places)
                },
                subtitle = if (!isSelectionMode && activeCluster != null) {
                    stringResource(
                        R.string.folder_manage_row_sub,
                        pluralStringResource(R.plurals.gallery_items_count, activeCluster.itemCount, activeCluster.itemCount),
                        activeCluster.coordinateLabel
                    )
                } else {
                    null
                },
                onBack = onBack,
                navigationIconOverride = when {
                    isSelectionMode -> {
                        {
                            IconButton(onClick = onClearSelection) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.gallery_action_clear_selection)
                                )
                            }
                        }
                    }
                    activeCluster != null -> {
                        {
                            IconButton(onClick = onCloseCluster) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.common_back)
                                )
                            }
                        }
                    }
                    else -> null
                },
                actions = {
                    if (isSelectionMode && selectedPhotosCount in 2..4 && onCompareSelected != null) {
                        Button(
                            onClick = onCompareSelected,
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Compare,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                stringResource(R.string.gallery_action_compare),
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    } else if (activeCluster == null) {
                        IconButton(onClick = onRefresh, enabled = !state.isLoading) {
                            Icon(
                                Icons.Default.Refresh,
                                contentDescription = stringResource(R.string.places_rescan_desc)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = stringResource(R.string.places_scanning),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        } else if (activeCluster != null) {
            val clusterScopeKey = "gallery:places:cluster:${activeCluster.id}"
            val initialClusterScroll = remember(clusterScopeKey) {
                ViewerReturnScrollCoordinator.Default.peekInitialScroll(clusterScopeKey)
            }
            val clusterGridState = remember(clusterScopeKey) {
                LazyGridState(initialClusterScroll.first, initialClusterScroll.second)
            }
            val clusterItemIds = remember(activeCluster.items) { activeCluster.items.map { it.id } }
            val clusterItemUris = remember(activeCluster.items) { activeCluster.items.map { it.uri.toString() } }
            val clusterSortResetTracker = remember(clusterScopeKey) {
                com.danielsapps.suite1337.core.gallery.GallerySortScrollResetTracker(state.sortOption)
            }
            LaunchedEffect(state.sortOption) {
                if (clusterSortResetTracker.onSortOptionObserved(state.sortOption)) {
                    ViewerReturnScrollCoordinator.Default.clearScope(clusterScopeKey)
                    clusterGridState.scrollToItem(0, 0)
                }
            }
            LaunchedEffect(activeCluster.items.firstOrNull()?.id, activeCluster.items.lastOrNull()?.id, activeCluster.items.size) {
                if (clusterSortResetTracker.onListOrderChanged()) {
                    clusterGridState.scrollToItem(0, 0)
                }
            }
            LaunchedEffect(clusterGridState.isScrollInProgress) {
                if (clusterGridState.isScrollInProgress) clusterSortResetTracker.onUserScrollStarted()
            }
            LaunchedEffect(clusterScopeKey, activeCluster.items.size) {
                if (activeCluster.items.isEmpty()) return@LaunchedEffect
                val maxSlot = (activeCluster.items.size - 1).coerceAtLeast(0)
                val resolved = ViewerReturnScrollCoordinator.Default.resolveAndConsumeViewerReturn(
                    clusterScopeKey, clusterItemIds, maxSlot, currentItemUris = clusterItemUris
                )
                if (resolved != null && resolved.hasPendingViewerReturn &&
                    (resolved.jumpedToOffScreenItem || clusterGridState.firstVisibleItemIndex != resolved.index ||
                        clusterGridState.firstVisibleItemScrollOffset != resolved.offsetPx)
                ) {
                    clusterGridState.scrollToItem(resolved.index, resolved.offsetPx)
                }
            }
            DisposableEffect(clusterGridState, clusterScopeKey) {
                onDispose {
                    if (activeCluster.items.isNotEmpty()) {
                        val vis = clusterGridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                        ViewerReturnScrollCoordinator.Default.recordLiveScroll(
                            clusterScopeKey, clusterGridState.firstVisibleItemIndex,
                            clusterGridState.firstVisibleItemScrollOffset, vis, activeCluster.items.size
                        )
                    }
                }
            }
            LazyVerticalGrid(
                state = clusterGridState,
                columns = GridCells.Adaptive(minSize = 112.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            ) {
                items(
                    items = activeCluster.items,
                    key = { it.id }
                ) { item ->
                    val isSelected = item.id in state.selectedItemIds
                    ClusterMediaThumb(
                        item = item,
                        isSelected = isSelected,
                        onClick = {
                            if (!isSelectionMode) {
                                val vis = clusterGridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                                ViewerReturnScrollCoordinator.Default.recordViewerOpen(
                                    clusterScopeKey, clusterGridState.firstVisibleItemIndex,
                                    clusterGridState.firstVisibleItemScrollOffset, vis, item.id
                                )
                            }
                            onItemClick(item)
                        },
                        onLongClick = { onItemLongClick(item) }
                    )
                }
            }
        } else if (state.viewMode == PlacesViewMode.MAP) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        FilterChip(
                            selected = state.viewMode == PlacesViewMode.MAP,
                            onClick = { onSetViewMode(PlacesViewMode.MAP) },
                            label = { Text(stringResource(R.string.places_mode_map)) },
                            leadingIcon = { Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = state.viewMode == PlacesViewMode.GRID,
                            onClick = { onSetViewMode(PlacesViewMode.GRID) },
                            label = { Text(stringResource(R.string.places_mode_grid)) },
                            leadingIcon = { Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = state.isGeotagModeActive,
                            onClick = onToggleGeotagMode,
                            label = { Text(stringResource(R.string.places_geotag_btn)) },
                            leadingIcon = { Icon(Icons.Default.AddLocationAlt, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        OutlinedButton(onClick = onImportTrack, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Route, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(stringResource(R.string.places_import_track_btn), modifier = Modifier.padding(start = 4.dp))
                        }
                        if (state.trackOverlay != null) {
                            Button(onClick = onBatchGeotagFromTrack, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.places_batch_gpx_btn))
                            }
                        }
                        OutlinedButton(onClick = onImportPmtiles, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(stringResource(R.string.places_import_pmtiles_btn), modifier = Modifier.padding(start = 4.dp))
                        }
                        state.installedPmtiles.forEach { file ->
                            FilterChip(
                                selected = state.activePmtilesPath == file.absolutePath,
                                onClick = {
                                    onSelectPmtiles(if (state.activePmtilesPath == file.absolutePath) null else file.absolutePath)
                                },
                                label = { Text(file.nameWithoutExtension, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                mapRootOrigin = coords.positionInRoot()
                            }
                    ) {
                        MapLibrePlacesMapView(
                            clusters = state.clusters,
                            trackOverlay = state.trackOverlay,
                            activePmtilesFile = state.activePmtilesFile,
                            isDarkTheme = isSystemInDarkTheme(),
                            showGeotagCrosshair = state.isGeotagModeActive,
                            onClusterClick = onOpenCluster,
                            onCenterChanged = { lat, lon ->
                                mapCenterLat = lat
                                mapCenterLon = lon
                            },
                            onMapReadyProjection = { proj -> mapProjector = proj }
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(10.dp)
                        ) {
                            Text(
                                text = String.format(Locale.US, "%.4f°, %.4f°", mapCenterLat, mapCenterLon),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    if (state.isGeotagModeActive) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.places_geotag_tray_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    state.geotagCandidate?.let { cand ->
                                        Button(
                                            onClick = { onGeotagAt(cand, mapCenterLat, mapCenterLon) },
                                            modifier = Modifier
                                                .padding(start = 8.dp)
                                                .heightIn(min = 48.dp)
                                        ) {
                                            Text(stringResource(R.string.places_geotag_save_pin))
                                        }
                                    }
                                }
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(state.allVisiblePhotos.take(30), key = { it.id }) { photo ->
                                        var itemRootPos by remember { mutableStateOf(Offset.Zero) }
                                        val isSelectedCand = state.geotagCandidate?.id == photo.id
                                        Box(
                                            modifier = Modifier
                                                .size(64.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .border(
                                                    width = if (isSelectedCand) 3.dp else 1.dp,
                                                    color = if (isSelectedCand) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                                    shape = RoundedCornerShape(10.dp)
                                                )
                                                .onGloballyPositioned { itemRootPos = it.positionInRoot() }
                                                .clickable { onSelectGeotagCandidate(photo) }
                                                .pointerInput(photo.id) {
                                                    detectDragGesturesAfterLongPress(
                                                        onDragStart = { startOffset ->
                                                            draggedItem = photo
                                                            dragPointerInRoot = itemRootPos + startOffset
                                                        },
                                                        onDrag = { change, _ ->
                                                            change.consume()
                                                            dragPointerInRoot = itemRootPos + change.position
                                                        },
                                                        onDragEnd = {
                                                            val dropItem = draggedItem
                                                            val localX = dragPointerInRoot.x - mapRootOrigin.x
                                                            val localY = dragPointerInRoot.y - mapRootOrigin.y
                                                            val projected = mapProjector?.invoke(localX, localY)
                                                            if (dropItem != null && projected != null && localY >= 0f) {
                                                                onGeotagAt(dropItem, projected.first, projected.second)
                                                            }
                                                            draggedItem = null
                                                        },
                                                        onDragCancel = { draggedItem = null }
                                                    )
                                                }
                                        ) {
                                            AsyncImage(
                                                model = photo.uri,
                                                contentDescription = photo.displayName,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                draggedItem?.let { item ->
                    Surface(
                        shadowElevation = 8.dp,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (dragPointerInRoot.x - 36f).roundToInt(),
                                    (dragPointerInRoot.y - mapRootOrigin.y).roundToInt().coerceAtLeast(0)
                                )
                            }
                            .size(56.dp)
                    ) {
                        AsyncImage(
                            model = item.uri,
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        } else {
            val placesClustersScopeKey = "gallery:places:clusters"
            val initialClustersScroll = remember(placesClustersScopeKey) {
                ViewerReturnScrollCoordinator.Default.peekInitialScroll(placesClustersScopeKey)
            }
            val clustersGridState = remember(placesClustersScopeKey) {
                LazyGridState(initialClustersScroll.first, initialClustersScroll.second)
            }
            DisposableEffect(clustersGridState, placesClustersScopeKey) {
                onDispose {
                    if (state.clusters.isNotEmpty()) {
                        val vis = clustersGridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                        ViewerReturnScrollCoordinator.Default.recordLiveScroll(
                            placesClustersScopeKey, clustersGridState.firstVisibleItemIndex,
                            clustersGridState.firstVisibleItemScrollOffset, vis, state.clusters.size
                        )
                    }
                }
            }
            LazyVerticalGrid(
                state = clustersGridState,
                columns = GridCells.Adaptive(minSize = 168.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            ) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "places_mode_toggle") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = state.viewMode == PlacesViewMode.MAP,
                            onClick = { onSetViewMode(PlacesViewMode.MAP) },
                            label = { Text(stringResource(R.string.places_mode_map)) },
                            leadingIcon = { Icon(Icons.Default.Map, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = state.viewMode == PlacesViewMode.GRID,
                            onClick = { onSetViewMode(PlacesViewMode.GRID) },
                            label = { Text(stringResource(R.string.places_mode_grid)) },
                            leadingIcon = { Icon(Icons.Default.GridView, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }, key = "places_summary") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.places_summary_header,
                                    pluralStringResource(R.plurals.places_clusters_count, state.clusters.size, state.clusters.size),
                                    pluralStringResource(R.plurals.places_geotagged_items_count, state.totalGeotaggedItems, state.totalGeotaggedItems)
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.places_summary_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (state.clusters.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "places_empty") {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.places_empty_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = state.errorMessage?.asString()
                                        ?: stringResource(R.string.places_empty_subtitle),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(
                        items = state.clusters,
                        key = { it.id }
                    ) { cluster ->
                        LocationClusterCard(
                            cluster = cluster,
                            onClick = {
                                val vis = clustersGridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                                ViewerReturnScrollCoordinator.Default.recordViewerOpen(
                                    placesClustersScopeKey,
                                    clustersGridState.firstVisibleItemIndex,
                                    clustersGridState.firstVisibleItemScrollOffset,
                                    vis,
                                    cluster.id
                                )
                                onOpenCluster(cluster.id)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationClusterCard(
    cluster: LocationCluster,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val request = remember(cluster.coverItem.uri, cluster.coverItem.dateModifiedSec) {
        ImageRequest.Builder(context)
            .data(cluster.coverItem.uri)
            .size(480)
            .build()
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.45f)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                AsyncImage(
                    model = request,
                    contentDescription = cluster.displayLabel,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Surface(
                    color = Color.Black.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "${cluster.itemCount}",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = cluster.displayLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (cluster.displayLabel != cluster.coordinateLabel) {
                    Text(
                        text = cluster.coordinateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClusterMediaThumb(
    item: GalleryMediaItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val request = remember(item.uri, item.dateModifiedSec) {
        ImageRequest.Builder(context)
            .data(item.uri)
            .size(360)
            .build()
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(
                if (isSelected) {
                    Modifier.border(2.5.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                } else Modifier
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        AsyncImage(
            model = request,
            contentDescription = item.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (item.isVideo) {
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = formatShortDuration(item.durationMs),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
        if (isSelected) {
            Surface(
                color = MaterialTheme.colorScheme.primary,
                shape = CircleShape,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = stringResource(R.string.gallery_action_selected_desc),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun PlacesScreenPreview() {
    _1337VideoEditorTheme {
        val sampleItem = GalleryMediaItem(
            id = "1",
            mediaStoreId = 1L,
            uri = Uri.parse("content://media/external/images/media/1"),
            displayName = "IMG_SF.jpg",
            mimeType = "image/jpeg",
            extension = "jpg",
            bucketId = "cam",
            bucketName = "Camera",
            relativePath = "DCIM/Camera",
            sizeBytes = 3_200_000L,
            dateModifiedSec = 1_760_000_000L,
            dateTakenMs = 1_760_000_000_000L,
            width = 4032,
            height = 3024,
            durationMs = 0L,
            isVideo = false
        )
        PlacesScreenContent(
            state = PlacesUiState(
                isLoading = false,
                viewMode = PlacesViewMode.GRID,
                clusters = listOf(
                    LocationCluster(
                        id = "sf",
                        latitude = 37.7749,
                        longitude = -122.4194,
                        displayLabel = "San Francisco, California",
                        coordinateLabel = "37.77°N, 122.42°W",
                        items = listOf(sampleItem),
                        coverItem = sampleItem
                    ),
                    LocationCluster(
                        id = "offline",
                        latitude = 35.6762,
                        longitude = 139.6503,
                        displayLabel = "35.68°N, 139.65°E",
                        coordinateLabel = "35.68°N, 139.65°E",
                        items = listOf(sampleItem),
                        coverItem = sampleItem
                    )
                ),
                totalGeotaggedItems = 2
            ),
            onRefresh = {},
            onOpenCluster = {},
            onCloseCluster = {},
            onItemClick = {},
            onItemLongClick = {},
            onClearSelection = {},
            onCompareSelected = {},
            onBack = {}
        )
    }
}
