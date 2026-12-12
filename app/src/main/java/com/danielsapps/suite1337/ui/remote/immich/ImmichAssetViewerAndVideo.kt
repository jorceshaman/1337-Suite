package com.danielsapps.suite1337.ui.remote.immich

import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.ThumbnailFitMode
import com.danielsapps.suite1337.core.navigation.ViewerReturnScrollCoordinator
import com.danielsapps.suite1337.core.remote.immich.ImmichAsset
import com.danielsapps.suite1337.core.remote.immich.ImmichMedia3StreamFactory
import com.danielsapps.suite1337.core.remote.immich.ImmichThumbSize
import com.danielsapps.suite1337.core.remote.immich.ImmichThumbnailRequest
import com.danielsapps.suite1337.core.remote.immich.ImmichVideoStreamConfig
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.components.StatusChip
import com.danielsapps.suite1337.ui.explorer.labelRes

@Composable
internal fun ImmichAssetGrid(
    assets: List<ImmichAsset>,
    selectedIds: Set<String>,
    isSelectionMode: Boolean,
    isLoading: Boolean,
    emptyText: String,
    imageLoader: ImageLoader,
    onAssetClick: (ImmichAsset) -> Unit,
    onAssetLongClick: (ImmichAsset) -> Unit,
    scrollScopeKey: String? = null,
    fitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP
) {
    if (isLoading && assets.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (assets.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val isNoCrop = fitMode == ThumbnailFitMode.NO_CROP
    val initialScroll = remember(scrollScopeKey) {
        if (scrollScopeKey != null) ViewerReturnScrollCoordinator.Default.peekInitialScroll(scrollScopeKey) else 0 to 0
    }
    val gridState = remember(scrollScopeKey) { LazyGridState(initialScroll.first, initialScroll.second) }
    val staggeredState = remember(scrollScopeKey) { LazyStaggeredGridState(initialScroll.first, initialScroll.second) }
    val assetIds = remember(assets) { assets.map { it.id } }

    LaunchedEffect(scrollScopeKey, assets.size, isNoCrop) {
        if (scrollScopeKey == null || assets.isEmpty()) return@LaunchedEffect
        val resolved = ViewerReturnScrollCoordinator.Default.resolveAndConsumeViewerReturn(
            scrollScopeKey, assetIds, (assets.size - 1).coerceAtLeast(0)
        )
        if (resolved != null && resolved.hasPendingViewerReturn) {
            if (isNoCrop) staggeredState.scrollToItem(resolved.index, resolved.offsetPx)
            else gridState.scrollToItem(resolved.index, resolved.offsetPx)
        }
    }
    DisposableEffect(scrollScopeKey, isNoCrop) {
        onDispose {
            if (scrollScopeKey != null && assets.isNotEmpty()) {
                val idx = if (isNoCrop) staggeredState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
                val off = if (isNoCrop) staggeredState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
                val vis = if (isNoCrop) staggeredState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                else gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
                ViewerReturnScrollCoordinator.Default.recordLiveScroll(scrollScopeKey, idx, off, vis, assets.size)
            }
        }
    }
    val handleAssetClick: (ImmichAsset) -> Unit = { asset ->
        if (scrollScopeKey != null && !isSelectionMode) {
            val idx = if (isNoCrop) staggeredState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
            val off = if (isNoCrop) staggeredState.firstVisibleItemScrollOffset else gridState.firstVisibleItemScrollOffset
            val vis = if (isNoCrop) staggeredState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
            else gridState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
            ViewerReturnScrollCoordinator.Default.recordViewerOpen(scrollScopeKey, idx, off, vis, asset.id)
        }
        onAssetClick(asset)
    }

    if (isNoCrop) {
        LazyVerticalStaggeredGrid(
            state = staggeredState,
            columns = StaggeredGridCells.Adaptive(minSize = 112.dp),
            contentPadding = PaddingValues(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalItemSpacing = 6.dp,
            modifier = Modifier.fillMaxSize()
        ) {
            staggeredItems(assets, key = { it.id }) { asset ->
                ImmichAssetTile(asset, asset.id in selectedIds, isSelectionMode, imageLoader, { handleAssetClick(asset) }, { onAssetLongClick(asset) }, fitMode = fitMode)
            }
        }
    } else {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = 112.dp),
            contentPadding = PaddingValues(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(assets, key = { it.id }) { asset ->
                ImmichAssetTile(asset, asset.id in selectedIds, isSelectionMode, imageLoader, { handleAssetClick(asset) }, { onAssetLongClick(asset) }, fitMode = fitMode)
            }
        }
    }
}

@Composable
internal fun ImmichAssetTile(
    asset: ImmichAsset,
    selected: Boolean,
    isSelectionMode: Boolean,
    imageLoader: ImageLoader,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    fitMode: ThumbnailFitMode = ThumbnailFitMode.SQUARED_CROP
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
    val tileAspect = if (fitMode == ThumbnailFitMode.NO_CROP && (asset.exif?.width ?: 0) > 0 && (asset.exif?.height ?: 0) > 0) {
        ((asset.exif!!.width!!.toFloat()) / (asset.exif.height!!.toFloat())).coerceIn(0.5f, 2.0f)
    } else 1f
    Box(
        modifier = Modifier
            .aspectRatio(tileAspect)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(width = if (selected) 3.dp else 0.dp, color = borderColor, shape = RoundedCornerShape(8.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        AsyncImage(
            model = ImmichThumbnailRequest(asset.id, ImmichThumbSize.THUMBNAIL),
            imageLoader = imageLoader,
            contentDescription = asset.originalFileName,
            contentScale = if (fitMode == ThumbnailFitMode.NO_CROP) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (asset.isVideo) {
            Surface(color = Color.Black.copy(alpha = 0.65f), shape = RoundedCornerShape(6.dp), modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
                Row(modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Rounded.PlayCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(12.dp))
                    Text(asset.durationText?.substringBefore('.') ?: stringResource(R.string.immich_scr_video_badge), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
            }
        }
        if (asset.isFavorite) {
            Icon(Icons.Rounded.Favorite, contentDescription = stringResource(R.string.immich_scr_btn_favorite), tint = Color(0xFFFF4D6D), modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(16.dp))
        }
        if (isSelectionMode || selected) {
            Box(
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).clip(CircleShape)
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center
            ) {
                if (selected) Icon(Icons.Rounded.CheckCircle, contentDescription = stringResource(R.string.immich_scr_selected_cd), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, UnstableApi::class)
@Composable
internal fun ImmichAssetDetailDialog(
    asset: ImmichAsset,
    settings: AppSettings = AppSettings(),
    streamConfig: ImmichVideoStreamConfig?,
    isLoadingStream: Boolean,
    isStagingEditor: Boolean,
    stagingProgressPercent: Int,
    imageLoader: ImageLoader,
    streamFactory: ImmichMedia3StreamFactory,
    onToggleFavorite: () -> Unit,
    onDownloadOriginal: () -> Unit,
    onOpenInUniversalPlayer: ((Uri) -> Unit)?,
    onEditTarget: (ImmichEditorTarget) -> Unit,
    onDismiss: () -> Unit
) {
    var showLocalAiPicker by remember(asset.id) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(asset.originalFileName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (asset.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = stringResource(R.string.immich_scr_toggle_fav_cd),
                        tint = if (asset.isFavorite) Color(0xFFFF4D6D) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (asset.isVideo) {
                    if (streamConfig != null) {
                        ImmichExoStreamPlayer(streamConfig, streamFactory)
                        if (onOpenInUniversalPlayer != null) {
                            OutlinedButton(onClick = { onOpenInUniversalPlayer(streamConfig.playbackUri) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.immich_scr_open_player))
                            }
                        }
                    } else if (isLoadingStream) {
                        Box(modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else {
                        AsyncImage(
                            model = ImmichThumbnailRequest(asset.id, ImmichThumbSize.PREVIEW),
                            imageLoader = imageLoader,
                            contentDescription = asset.originalFileName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))
                        )
                    }
                } else {
                    AsyncImage(
                        model = ImmichThumbnailRequest(asset.id, ImmichThumbSize.PREVIEW),
                        imageLoader = imageLoader,
                        contentDescription = asset.originalFileName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 320.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    StatusChip(label = { Text(stringResource(asset.type.labelRes)) }, modifier = Modifier.heightIn(min = 30.dp))
                    if (asset.fileSizeBytes > 0L) StatusChip(label = { Text(ServiceQuotaMonitor.formatBytes(asset.fileSizeBytes)) }, modifier = Modifier.heightIn(min = 30.dp))
                    asset.exif?.cameraSummary?.let { cam -> StatusChip(label = { Text(cam) }, modifier = Modifier.heightIn(min = 30.dp)) }
                    asset.exif?.locationSummary?.let { loc -> StatusChip(label = { Text(loc) }, modifier = Modifier.heightIn(min = 30.dp)) }
                    if (asset.exif?.width != null && asset.exif.height != null) {
                        StatusChip(label = { Text("${asset.exif.width}×${asset.exif.height}") }, modifier = Modifier.heightIn(min = 30.dp))
                    }
                }

                if (isStagingEditor) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (stagingProgressPercent > 0) stringResource(R.string.immich_scr_staging_pct, stagingProgressPercent) else stringResource(R.string.immich_scr_staging),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (stagingProgressPercent in 1..99) LinearProgressIndicator(progress = { stagingProgressPercent / 100f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }

                val canLayerStudio = settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)
                val canMediaStudio = settings.isFeatureVisible(AppFeature.MEDIA_STUDIO)
                val visibleImageTargets = listOf(
                    ImmichEditorTarget.AI_ENHANCER_STUDIO to AppFeature.AI_IMAGE_ENHANCER,
                    ImmichEditorTarget.IOPAINT_STUDIO to AppFeature.IOPAINT_STUDIO,
                    ImmichEditorTarget.VISION_AI_STUDIO to AppFeature.AI_VISION_LLM_STUDIO,
                    ImmichEditorTarget.WORKFLOW_BUILDER to AppFeature.WORKFLOW_BUILDER,
                    ImmichEditorTarget.LOCAL_AI_BG_REMOVER to AppFeature.LOCAL_AI_BG_REMOVER,
                    ImmichEditorTarget.LOCAL_AI_MAGIC_ERASER to AppFeature.LOCAL_AI_MAGIC_ERASER,
                    ImmichEditorTarget.LOCAL_AI_UPSCALER_FACE to AppFeature.LOCAL_AI_UPSCALER_FACE,
                    ImmichEditorTarget.LOCAL_AI_OCR to AppFeature.LOCAL_AI_OCR,
                    ImmichEditorTarget.LOCAL_AI_AUTO_TAGGER to AppFeature.LOCAL_AI_AUTO_TAGGING,
                    ImmichEditorTarget.BATCH_IMAGE_STUDIO to AppFeature.BATCH_IMAGE
                ).filter { (_, feature) -> settings.isFeatureVisible(feature) }.map { it.first }
                val primaryLocalAiTarget = visibleImageTargets.firstOrNull { it != ImmichEditorTarget.BATCH_IMAGE_STUDIO }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if ((asset.isImage && canLayerStudio) || (!asset.isImage && canMediaStudio)) {
                        Button(
                            onClick = { onEditTarget(if (asset.isImage) ImmichEditorTarget.LAYER_PHOTO_STUDIO else ImmichEditorTarget.MEDIA_STUDIO) },
                            enabled = !isStagingEditor,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(if (asset.isImage) R.string.immich_scr_edit_layer else R.string.immich_scr_edit_media))
                        }
                    }
                    if (asset.isImage) {
                        if (canMediaStudio) {
                            OutlinedButton(onClick = { onEditTarget(ImmichEditorTarget.MEDIA_STUDIO) }, enabled = !isStagingEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.immich_scr_media_studio))
                            }
                        }
                        if (primaryLocalAiTarget != null) {
                            OutlinedButton(onClick = { onEditTarget(primaryLocalAiTarget) }, enabled = !isStagingEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text("  " + stringResource(R.string.immich_scr_edit_local_ai))
                            }
                        }
                        if (visibleImageTargets.isNotEmpty()) {
                            TextButton(onClick = { showLocalAiPicker = !showLocalAiPicker }, enabled = !isStagingEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(if (showLocalAiPicker) R.string.immich_scr_hide_ai_tools else R.string.immich_scr_choose_ai_tool))
                            }
                        }
                    }
                    if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                        OutlinedButton(onClick = { onEditTarget(ImmichEditorTarget.INSPECTOR) }, enabled = !isStagingEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            Text("  " + stringResource(R.string.immich_scr_inspect_exif))
                        }
                    }
                    OutlinedButton(onClick = onDownloadOriginal, enabled = !isStagingEditor, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("  " + stringResource(R.string.immich_scr_download_original))
                    }
                }
                AnimatedVisibility(visible = showLocalAiPicker && asset.isImage && visibleImageTargets.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        visibleImageTargets.forEach { target ->
                            FilterChip(selected = false, onClick = { onEditTarget(target) }, label = { Text(stringResource(target.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.posix_btn_close)) } }
    )
}

@OptIn(UnstableApi::class)
@Composable
private fun ImmichExoStreamPlayer(streamConfig: ImmichVideoStreamConfig, streamFactory: ImmichMedia3StreamFactory) {
    val context = LocalContext.current
    var streamError by remember(streamConfig.assetId) { mutableStateOf<UiText?>(null) }
    var triedOriginalFallback by remember(streamConfig.assetId) { mutableStateOf(false) }

    val exoPlayer = remember(streamConfig.assetId, streamConfig.playbackUri) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(streamFactory.createMediaSourceFactory(streamConfig))
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(streamConfig.playbackUri))
                prepare()
                playWhenReady = true
            }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!triedOriginalFallback && streamConfig.originalFallbackUri != streamConfig.playbackUri) {
                    triedOriginalFallback = true
                    exoPlayer.setMediaItem(MediaItem.fromUri(streamConfig.originalFallbackUri))
                    exoPlayer.prepare()
                    exoPlayer.playWhenReady = true
                } else streamError = UiText.StringResource(R.string.immich_scr_stream_error)
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    useController = true
                    player = exoPlayer
                }
            },
            update = { view -> if (view.player !== exoPlayer) view.player = exoPlayer },
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color.Black)
        )
        streamError?.let { err -> Text(err.asString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    }
}
