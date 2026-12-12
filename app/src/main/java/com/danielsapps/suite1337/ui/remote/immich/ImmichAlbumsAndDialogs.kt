package com.danielsapps.suite1337.ui.remote.immich

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoAlbum
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.remote.immich.ImmichAlbum
import com.danielsapps.suite1337.core.remote.immich.ImmichAsset
import com.danielsapps.suite1337.core.remote.immich.ImmichAssetType
import com.danielsapps.suite1337.core.remote.immich.ImmichSearchFilter
import com.danielsapps.suite1337.core.remote.immich.ImmichThumbSize
import com.danielsapps.suite1337.core.remote.immich.ImmichThumbnailRequest
import com.danielsapps.suite1337.ui.components.SuiteSwitch

@Composable
internal fun ImmichTimelineTab(
    state: ImmichBrowserUiState,
    imageLoader: ImageLoader,
    onToggleBucket: (String) -> Unit,
    onAssetClick: (ImmichAsset) -> Unit,
    onAssetLongClick: (ImmichAsset) -> Unit,
    scrollScopeKey: String = "immich:timeline",
    fitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP
) {
    if (state.isLoading && state.buckets.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (state.buckets.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.immich_scr_empty_timeline), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val initialScroll = remember(scrollScopeKey) {
        ViewerReturnScrollCoordinator.Default.peekInitialScroll(scrollScopeKey)
    }
    val gridState = remember(scrollScopeKey) { LazyGridState(initialScroll.first, initialScroll.second) }
    DisposableEffect(gridState, scrollScopeKey) {
        onDispose {
            val total = state.buckets.size
            if (total > 0) {
                val vis = gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                ViewerReturnScrollCoordinator.Default.recordLiveScroll(
                    scrollScopeKey, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset, vis, total
                )
            }
        }
    }
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(minSize = 112.dp),
        contentPadding = PaddingValues(10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        state.buckets.forEach { bucket ->
            val isExpanded = bucket.timeBucket in state.expandedBuckets
            val isBucketLoading = bucket.timeBucket in state.loadingBuckets
            val assets = state.bucketAssets[bucket.timeBucket].orEmpty()
            item(key = "hdr_${bucket.timeBucket}", span = { GridItemSpan(maxLineSpan) }) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onToggleBucket(bucket.timeBucket) }
                ) {
                    Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(bucket.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            Text(pluralStringResource(R.plurals.immich_scr_assets_count, bucket.count, bucket.count), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isBucketLoading) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(
                            imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = stringResource(if (isExpanded) R.string.immich_scr_collapse_month_cd else R.string.immich_scr_expand_month_cd)
                        )
                    }
                }
            }
            if (isExpanded && assets.isNotEmpty()) {
                items(items = assets, key = { "tl_${bucket.timeBucket}_${it.id}" }) { asset ->
                    ImmichAssetTile(
                        asset, asset.id in state.selectedAssetIds, state.isSelectionMode, imageLoader,
                        {
                            if (!state.isSelectionMode) {
                                val vis = gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                                ViewerReturnScrollCoordinator.Default.recordViewerOpen(
                                    scrollScopeKey, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset, vis, asset.id
                                )
                            }
                            onAssetClick(asset)
                        },
                        { onAssetLongClick(asset) },
                        fitMode = fitMode
                    )
                }
            }
        }
    }
}

@Composable
internal fun ImmichAlbumsTab(
    albums: List<ImmichAlbum>,
    isLoading: Boolean,
    imageLoader: ImageLoader,
    onCreateAlbum: () -> Unit,
    onOpenAlbum: (ImmichAlbum) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(pluralStringResource(R.plurals.immich_scr_albums_count, albums.size, albums.size), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(end = 8.dp))
            OutlinedButton(onClick = onCreateAlbum, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Rounded.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  " + stringResource(R.string.immich_scr_btn_new_album))
            }
        }
        if (isLoading && albums.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (albums.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.immich_scr_empty_albums), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 156.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(albums, key = { it.id }) { album ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { onOpenAlbum(album) }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column {
                            Box(modifier = Modifier.fillMaxWidth().aspectRatio(1.25f).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                                val thumbId = album.thumbnailAssetId
                                if (!thumbId.isNullOrBlank()) {
                                    AsyncImage(model = ImmichThumbnailRequest(thumbId, ImmichThumbSize.THUMBNAIL), imageLoader = imageLoader, contentDescription = album.albumName, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                } else Icon(Icons.Rounded.PhotoAlbum, contentDescription = null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(album.albumName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val countLabel = pluralStringResource(R.plurals.immich_scr_items_count, album.assetCount, album.assetCount)
                                Text(if (album.isShared) stringResource(R.string.immich_scr_album_shared, countLabel) else countLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
internal fun ImmichSearchTab(
    state: ImmichBrowserUiState,
    imageLoader: ImageLoader,
    onUpdateFilter: ((ImmichSearchFilter) -> ImmichSearchFilter) -> Unit,
    onSearch: () -> Unit,
    onClear: () -> Unit,
    onAssetClick: (ImmichAsset) -> Unit,
    onAssetLongClick: (ImmichAsset) -> Unit,
    fitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP
) {
    var showExifFilters by remember { mutableStateOf(true) }
    val filter = state.searchFilter
    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = filter.query,
                onValueChange = { q -> onUpdateFilter { it.copy(query = q) } },
                label = { Text(stringResource(R.string.immich_scr_search_label)) },
                placeholder = { Text(stringResource(R.string.immich_scr_search_hint)) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { showExifFilters = !showExifFilters }) {
                        Icon(Icons.Rounded.FilterList, contentDescription = stringResource(R.string.immich_scr_toggle_filters_cd))
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            AnimatedVisibility(visible = showExifFilters) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = filter.mediaType == null, onClick = { onUpdateFilter { it.copy(mediaType = null) } }, label = { Text(stringResource(R.string.immich_scr_filter_all)) }, modifier = Modifier.heightIn(min = 48.dp))
                        FilterChip(
                            selected = filter.mediaType == ImmichAssetType.IMAGE,
                            onClick = { onUpdateFilter { it.copy(mediaType = ImmichAssetType.IMAGE) } },
                            label = { Text(stringResource(R.string.immich_scr_filter_photos)) },
                            leadingIcon = { Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = filter.mediaType == ImmichAssetType.VIDEO,
                            onClick = { onUpdateFilter { it.copy(mediaType = ImmichAssetType.VIDEO) } },
                            label = { Text(stringResource(R.string.immich_scr_filter_videos)) },
                            leadingIcon = { Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = filter.favoritesOnly,
                            onClick = { onUpdateFilter { it.copy(favoritesOnly = !it.favoritesOnly) } },
                            label = { Text(stringResource(R.string.immich_scr_filter_favorites)) },
                            leadingIcon = { Icon(Icons.Rounded.Favorite, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = filter.cameraMake, onValueChange = { v -> onUpdateFilter { it.copy(cameraMake = v) } }, label = { Text(stringResource(R.string.immich_scr_camera_make)) }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = filter.cameraModel, onValueChange = { v -> onUpdateFilter { it.copy(cameraModel = v) } }, label = { Text(stringResource(R.string.immich_scr_camera_model)) }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = filter.city, onValueChange = { v -> onUpdateFilter { it.copy(city = v) } }, label = { Text(stringResource(R.string.immich_scr_city)) }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = filter.country, onValueChange = { v -> onUpdateFilter { it.copy(country = v) } }, label = { Text(stringResource(R.string.immich_scr_country)) }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = filter.takenAfterIso, onValueChange = { v -> onUpdateFilter { it.copy(takenAfterIso = v) } }, label = { Text(stringResource(R.string.immich_scr_taken_after)) }, placeholder = { Text(stringResource(R.string.immich_scr_taken_after_hint)) }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = filter.takenBeforeIso, onValueChange = { v -> onUpdateFilter { it.copy(takenBeforeIso = v) } }, label = { Text(stringResource(R.string.immich_scr_taken_before)) }, placeholder = { Text(stringResource(R.string.immich_scr_taken_before_hint)) }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onSearch, enabled = !state.isLoading, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("  " + stringResource(R.string.immich_scr_btn_search))
                }
                OutlinedButton(onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.immich_scr_btn_reset_filters))
                }
            }
        }
        HorizontalDivider()
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (!state.hasSearched && !state.isLoading) {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.immich_scr_search_empty_prompt), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                ImmichAssetGrid(
                    state.searchResults, state.selectedAssetIds, state.isSelectionMode, state.isLoading,
                    stringResource(R.string.immich_scr_empty_search), imageLoader, onAssetClick, onAssetLongClick,
                    scrollScopeKey = "immich:search",
                    fitMode = fitMode
                )
            }
        }
    }
}

@Composable
internal fun ImmichCreateAlbumDialog(onConfirm: (name: String, description: String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.immich_scr_create_album_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.immich_scr_album_name_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text(stringResource(R.string.immich_scr_album_desc_label)) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name, description) }, enabled = name.isNotBlank()) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("  " + stringResource(R.string.immich_scr_btn_create))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
internal fun ImmichAlbumPickerDialog(albums: List<ImmichAlbum>, onSelectAlbum: (ImmichAlbum) -> Unit, onCreateNew: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.immich_scr_add_album_title)) },
        text = {
            if (albums.isEmpty()) Text(stringResource(R.string.immich_scr_no_albums_yet))
            else {
                val maxDialogListHeight = (LocalConfiguration.current.screenHeightDp * 0.55f).dp
                LazyColumn(modifier = Modifier.heightIn(max = maxDialogListHeight), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(albums, key = { it.id }) { album ->
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), onClick = { onSelectAlbum(album) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(album.albumName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("${album.assetCount}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { OutlinedButton(onClick = onCreateNew) { Text(stringResource(R.string.immich_scr_btn_new_album)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}

@Composable
internal fun ImmichAutoUploadDialog(enabled: Boolean, albumName: String, onSave: (Boolean, String) -> Unit, onDismiss: () -> Unit) {
    var draftEnabled by remember(enabled) { mutableStateOf(enabled) }
    var draftAlbum by remember(albumName) { mutableStateOf(albumName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.immich_scr_auto_upload_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.immich_scr_auto_upload_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.immich_scr_auto_upload_enable), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    SuiteSwitch(checked = draftEnabled, onCheckedChange = { draftEnabled = it })
                }
                if (draftEnabled) {
                    OutlinedTextField(value = draftAlbum, onValueChange = { draftAlbum = it }, label = { Text(stringResource(R.string.immich_scr_auto_upload_album_label)) }, placeholder = { Text(stringResource(R.string.immich_scr_auto_upload_album_hint)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(draftEnabled, draftAlbum.trim()) }) { Text(stringResource(R.string.immich_scr_btn_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } }
    )
}
