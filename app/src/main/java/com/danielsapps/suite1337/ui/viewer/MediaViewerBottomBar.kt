package com.danielsapps.suite1337.ui.viewer

import android.content.Context
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.gallery.viewer.ViewerActionCapabilities
import com.danielsapps.suite1337.ui.gallery.viewer.ViewerActionsModelBuilder
import com.danielsapps.suite1337.ui.gallery.viewer.ViewerPrimaryActionId

/**
 * Fixed, non-scrolling primary viewer action bar exposing strictly `<= 5` evenly spaced,
 * labeled actions (`Crop, Edit, Share, Delete, More` on photos).
 */
@Composable
internal fun BoxScope.MediaViewerBottomOverlayBar(
    ui: MediaViewerOverlayUiState,
    state: MediaViewerUiState,
    playerState: HybridPlayerState,
    settings: AppSettings,
    currentItem: GalleryMediaItem?,
    isInPip: Boolean,
    viewModel: MediaViewerViewModel,
    onEditPhotoConvert: (Uri) -> Unit,
    onEditPhotoFrame: (Uri) -> Unit,
    onEditPhotoStripExif: (Uri) -> Unit,
    onOpenLayerStudio: ((Uri) -> Unit)?,
    onOpenRawLutStudio: ((Uri) -> Unit)?,
    onOpenColorPicker: ((Uri) -> Unit)?,
    onArchiveToPaperless: ((GalleryMediaItem) -> Unit)?,
    onScanAsDocument: ((Uri) -> Unit)?,
    onOpenLocalAiStudio: ((Uri) -> Unit)?,
    onOpenInAiEnhancer: ((Uri) -> Unit)?,
    onEditVideoTrim: (Uri) -> Unit,
    onEditVideoConvert: (Uri) -> Unit,
    onEditVideoTransform: (Uri) -> Unit,
    onEditVideoPower: (Uri) -> Unit,
    onEditVideoFrameGrab: (Uri) -> Unit,
    onOpenFullInspector: (Uri) -> Unit,
    onOpenVisionAiStudio: ((Uri, String?) -> Unit)?,
    onSmartShare: ((List<Uri>) -> Unit)?,
    onLocalSend: ((List<Uri>) -> Unit)?,
    onTryRepairUri: ((Uri) -> Unit)?,
    onPlayAsBackgroundAudio: ((GalleryMediaItem, Long, Float) -> Unit)?,
    context: Context,
    dlnaCastController: DlnaCastSessionController?,
    onBuildDlnaCastSpec: ((GalleryMediaItem, Long) -> DlnaCastMediaSpec)?,
    onRevealInExplorer: ((GalleryMediaItem) -> Unit)?,
    launchWallpaperPicker: (GalleryMediaItem) -> Unit,
    launchExternalEditor: (GalleryMediaItem) -> Unit
) {
    AnimatedVisibility(
        visible = ui.chromeVisible && !isInPip && !ui.showQuickCropOverlay && currentItem != null && !currentItem.isVideo,
        enter = fadeIn(animationSpec = tween(180)),
        exit = fadeOut(animationSpec = tween(180)),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .onGloballyPositioned { coords ->
                ui.bottomActionBarTopY = coords.positionInParent().y
            }
    ) {
        currentItem?.let { item ->
            val canShare = onSmartShare != null && settings.isFeatureVisible(AppFeature.SMART_SHARE)
            val partition = remember(item.isVideo, item.isAudio, canShare) {
                ViewerActionsModelBuilder.buildPartition(
                    ViewerActionCapabilities(
                        isVideo = item.isVideo,
                        isAudio = item.isAudio,
                        canShare = canShare
                    )
                )
            }
            Surface(
                color = Color.Black.copy(alpha = 0.80f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    partition.primaryBarActions.forEach { actionId ->
                        when (actionId) {
                            ViewerPrimaryActionId.CROP -> PrimaryViewerBarButton(
                                icon = Icons.Rounded.Crop,
                                label = stringResource(R.string.viewer_primary_crop),
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.weight(1f),
                                onClick = { ui.showQuickCropOverlay = true }
                            )
                            ViewerPrimaryActionId.TRIM_CROP -> PrimaryViewerBarButton(
                                icon = Icons.Rounded.ContentCut,
                                label = stringResource(R.string.viewer_primary_trim_crop),
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    viewModel.pauseVideo()
                                    onEditVideoTrim(item.uri)
                                }
                            )
                            ViewerPrimaryActionId.PLAY_PAUSE -> PrimaryViewerBarButton(
                                icon = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                label = stringResource(
                                    if (playerState.isPlaying) R.string.player_action_pause else R.string.player_action_play
                                ),
                                tint = Color(0xFF80D8FF),
                                modifier = Modifier.weight(1f),
                                onClick = viewModel::togglePlayPause
                            )
                            ViewerPrimaryActionId.EDIT -> PrimaryViewerBarButton(
                                icon = Icons.Rounded.Tune,
                                label = stringResource(R.string.viewer_primary_edit),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    viewModel.pauseVideo()
                                    if (item.isAudio) onEditVideoConvert(item.uri)
                                    else onEditPhotoConvert(item.uri)
                                }
                            )
                            ViewerPrimaryActionId.SHARE -> PrimaryViewerBarButton(
                                icon = Icons.Rounded.Share,
                                label = stringResource(R.string.viewer_primary_share),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    viewModel.pauseVideo()
                                    onSmartShare?.invoke(listOf(item.uri))
                                }
                            )
                            ViewerPrimaryActionId.DELETE -> PrimaryViewerBarButton(
                                icon = Icons.Rounded.DeleteOutline,
                                label = stringResource(R.string.viewer_primary_delete),
                                tint = Color(0xFFFF8A80),
                                modifier = Modifier.weight(1f),
                                onClick = { ui.showDeleteDialog = true }
                            )
                            ViewerPrimaryActionId.MORE -> PrimaryViewerBarButton(
                                icon = Icons.Rounded.MoreHoriz,
                                label = stringResource(R.string.viewer_primary_more),
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    ui.showActionsSheet = true
                                    ui.videoInteractionEpoch++
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrimaryViewerBarButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
