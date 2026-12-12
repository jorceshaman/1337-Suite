package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding

import android.content.Context
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.LocalPipHostController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.gallery.AlbumTransferAction


internal class MediaViewerOverlayUiState {
    var chromeVisible by mutableStateOf(true)
    var isCurrentPageZoomed by mutableStateOf(false)
    var currentPageScale by mutableFloatStateOf(ViewerGestureEngine.MIN_ZOOM)
    var resetZoomEpoch by mutableIntStateOf(0)
    var showViewerOverflow by mutableStateOf(false)
    var videoInteractionEpoch by mutableIntStateOf(0)
    var bottomActionBarTopY by mutableStateOf<Float?>(null)
    var showInfoSheet by mutableStateOf(false)
    var showPropertiesSheet by mutableStateOf(false)
    var showTrackSheet by mutableStateOf(false)
    var showSlideshowSheet by mutableStateOf(false)
    var showCastSheet by mutableStateOf(false)
    var activeAlbumAction by mutableStateOf<AlbumTransferAction?>(null)
    var showDeleteDialog by mutableStateOf(false)
    var showHistogram by mutableStateOf(false)
    var showClippingZebra by mutableStateOf(false)
    var photoRotationDeg by mutableIntStateOf(0)
    var photoMirrorHorizontal by mutableStateOf(false)
    var slideshowActive by mutableStateOf(false)
    var slideshowIntervalSec by mutableIntStateOf(3)
    var slideshowLoop by mutableStateOf(true)
    var slideshowShuffle by mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.MediaViewerTopOverlays(
    ui: MediaViewerOverlayUiState,
    state: MediaViewerUiState,
    playerState: HybridPlayerState,
    settings: AppSettings,
    currentItem: GalleryMediaItem?,
    isCurrentFavorite: Boolean,
    isInPip: Boolean,
    pagerState: androidx.compose.foundation.pager.PagerState,
    viewModel: MediaViewerViewModel,
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    snackbarHostState: SnackbarHostState,
    dlnaCastController: DlnaCastSessionController?,
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry?,
    onBuildDlnaCastSpec: ((GalleryMediaItem, Long) -> DlnaCastMediaSpec)?,
    onBack: () -> Unit,
    openInfoForCurrent: () -> Unit,
    launchWallpaperPicker: (GalleryMediaItem) -> Unit,
    onOpenFullInspector: (Uri) -> Unit,
    onOpenColorPicker: ((Uri) -> Unit)?,
    onScanAsDocument: ((Uri) -> Unit)?,
    onArchiveToPaperless: ((GalleryMediaItem) -> Unit)?,
    onOpenInAiEnhancer: ((Uri) -> Unit)?,
    onOpenLocalAiStudio: ((Uri) -> Unit)?,
    onOpenVisionAiStudio: ((Uri, String?) -> Unit)?,
    onRevealInExplorer: ((GalleryMediaItem) -> Unit)?,
    onSmartShare: ((List<Uri>) -> Unit)?,
    onLocalSend: ((List<Uri>) -> Unit)?,
    onTryRepairUri: ((Uri) -> Unit)?,
    onPlayAsBackgroundAudio: ((GalleryMediaItem, Long, Float) -> Unit)?
) {
        val pipHost = LocalPipHostController.current
        // Top Overlay Bar
        AnimatedVisibility(
            visible = ui.chromeVisible && !isInPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.68f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.statusBarsPadding()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.common_back),
                                tint = Color.White
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentItem?.displayName ?: "",
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            currentItem?.let { item ->
                                val posText = "${pagerState.currentPage + 1} / ${state.items.size}"
                                val badgePart = item.formatBadge?.let { " • $it" }.orEmpty()
                                Text(
                                    text = "${item.bucketName} • $posText$badgePart",
                                    color = Color.White.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        currentItem?.let { item ->
                            IconButton(onClick = { viewModel.toggleFavorite(item) }) {
                                Icon(
                                    imageVector = if (isCurrentFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    contentDescription = stringResource(
                                        if (isCurrentFavorite) {
                                            R.string.viewer_fav_remove_desc
                                        } else {
                                            R.string.viewer_fav_add_desc
                                        }
                                    ),
                                    tint = if (isCurrentFavorite) Color(0xFFFF5252) else Color.White
                                )
                            }
                            if (state.items.size > 1) {
                                IconButton(
                                    onClick = {
                                        if (ui.slideshowActive) {
                                            ui.slideshowActive = false
                                        } else {
                                            ui.showSlideshowSheet = true
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (ui.slideshowActive) Icons.Default.StopCircle else Icons.Default.Slideshow,
                                        contentDescription = stringResource(
                                            if (ui.slideshowActive) {
                                                R.string.viewer_slideshow_stop_desc
                                            } else {
                                                R.string.viewer_slideshow_start_desc
                                            }
                                        ),
                                        tint = if (ui.slideshowActive) Color(0xFF80D8FF) else Color.White
                                    )
                                }
                            }
                            if (dlnaCastController != null &&
                                onBuildDlnaCastSpec != null &&
                                settings.isFeatureVisible(AppFeature.DLNA_CASTING) &&
                                (item.isVideo || item.isAudio)
                            ) {
                                IconButton(onClick = { ui.showCastSheet = true }) {
                                    Icon(
                                        imageVector = Icons.Default.Cast,
                                        contentDescription = stringResource(R.string.viewer_cast_dlna_cd),
                                        tint = Color.White
                                    )
                                }
                            }
                            if (item.isVideo && settings.isFeatureVisible(AppFeature.PIP_PLAYBACK) && pipHost != null) {
                                IconButton(
                                    onClick = {
                                        val effW = playerState.videoWidth.takeIf { it > 0 } ?: (item.width.takeIf { it > 0 } ?: 16)
                                        val effH = playerState.videoHeight.takeIf { it > 0 } ?: (item.height.takeIf { it > 0 } ?: 9)
                                        pipHost.requestEnterPip(effW, effH)
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PictureInPictureAlt,
                                        contentDescription = stringResource(R.string.viewer_pip_desc),
                                        tint = Color.White
                                    )
                                }
                            }
                            if (item.isVideo && settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) && settings.backgroundAudioEnabled) {
                                IconButton(
                                    onClick = {
                                        val pos = viewModel.releaseVideoForBackgroundAudioHandoff()
                                        if (onPlayAsBackgroundAudio != null) {
                                            onPlayAsBackgroundAudio(item, pos, playerState.playbackSpeed)
                                        } else {
                                            BackgroundAudioPlaybackService.startBackgroundPlayback(
                                                context = context,
                                                uri = item.uri,
                                                title = item.displayName,
                                                positionMs = pos
                                            )
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Headphones,
                                        contentDescription = stringResource(R.string.viewer_play_background_desc),
                                        tint = Color.White
                                    )
                                }
                            }
                            IconButton(onClick = { openInfoForCurrent() }) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = stringResource(R.string.viewer_info_exif_desc),
                                    tint = Color.White
                                )
                            }
                            if (!item.isAudio) {
                                IconButton(onClick = { ui.showHistogram = !ui.showHistogram }) {
                                    Icon(
                                        imageVector = Icons.Default.BarChart,
                                        contentDescription = stringResource(R.string.hist_toggle_cd),
                                        tint = if (ui.showHistogram) Color(0xFF80D8FF) else Color.White
                                    )
                                }
                            }
                            val topConvLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                            val topConvRef = remember(item) {
                                com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.fromGalleryMediaItem(item)
                            }
                            val canConvertTopItem = topConvLauncher != null &&
                                com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(topConvRef), settings)
                            Box {
                                IconButton(
                                    onClick = {
                                        ui.showViewerOverflow = !ui.showViewerOverflow
                                        ui.videoInteractionEpoch++
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = stringResource(R.string.viewer_cd_more_options),
                                        tint = Color.White
                                    )
                                }
                                DropdownMenu(
                                    expanded = ui.showViewerOverflow,
                                    onDismissRequest = {
                                        ui.showViewerOverflow = false
                                        ui.videoInteractionEpoch++
                                    }
                                ) {
                                    if (ui.currentPageScale > ViewerGestureEngine.ZOOMED_THRESHOLD) {
                                        DropdownMenuItem(
                                            leadingIcon = { Icon(Icons.Default.AspectRatio, contentDescription = null) },
                                            text = { Text(stringResource(R.string.viewer_reset_zoom_chip)) },
                                            onClick = {
                                                ui.showViewerOverflow = false
                                                ui.resetZoomEpoch++
                                                ui.videoInteractionEpoch++
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                                        text = { Text(stringResource(R.string.viewer_info_exif_desc)) },
                                        onClick = {
                                            ui.showViewerOverflow = false
                                            openInfoForCurrent()
                                        }
                                    )
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                                        text = { Text(stringResource(R.string.props_sheet_title)) },
                                        onClick = {
                                            ui.showViewerOverflow = false
                                            ui.showPropertiesSheet = true
                                        }
                                    )
                                    if (!item.isAudio) {
                                        DropdownMenuItem(
                                            leadingIcon = { Icon(Icons.Default.BarChart, contentDescription = null) },
                                            text = { Text(stringResource(R.string.hist_toggle_cd)) },
                                            onClick = {
                                                ui.showViewerOverflow = false
                                                ui.showHistogram = !ui.showHistogram
                                                ui.videoInteractionEpoch++
                                            }
                                        )
                                    }
                                    if (canConvertTopItem) {
                                        DropdownMenuItem(
                                            leadingIcon = { Icon(Icons.Default.Transform, contentDescription = null) },
                                            text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                            onClick = {
                                                ui.showViewerOverflow = false
                                                viewModel.pauseVideo()
                                                topConvLauncher(listOf(topConvRef))
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (state.isTransferring || state.isScanningQr) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }

        // Compact Reset Zoom (1.0x) chip whenever overlay is visible while zoomed in
        AnimatedVisibility(
            visible = ui.chromeVisible && !isInPip && ui.currentPageScale > ViewerGestureEngine.ZOOMED_THRESHOLD,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 68.dp, end = 12.dp)
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.80f),
                shape = RoundedCornerShape(24.dp),
                onClick = {
                    ui.resetZoomEpoch++
                    ui.videoInteractionEpoch++
                },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AspectRatio,
                        contentDescription = null,
                        tint = Color(0xFF80D8FF),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.viewer_reset_zoom_chip),
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Active Slideshow Floating Pill (when running)
        AnimatedVisibility(
            visible = ui.slideshowActive && !isInPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = if (ui.chromeVisible) 68.dp else 12.dp)
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.78f),
                shape = RoundedCornerShape(24.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Slideshow,
                        contentDescription = null,
                        tint = Color(0xFF80D8FF),
                        modifier = Modifier.size(18.dp)
                    )
                    var slideshowText = stringResource(R.string.viewer_slideshow_badge, ui.slideshowIntervalSec)
                    if (ui.slideshowShuffle) {
                        slideshowText = stringResource(R.string.viewer_slideshow_with_shuffle, slideshowText)
                    }
                    if (ui.slideshowLoop) {
                        slideshowText = stringResource(R.string.viewer_slideshow_with_loop, slideshowText)
                    }
                    Text(
                        text = slideshowText,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium
                    )
                    TextButton(onClick = { ui.slideshowActive = false }) {
                        Text(stringResource(R.string.viewer_action_stop), color = Color(0xFFFF8A80))
                    }
                }
            }
        }

        // Live Rotate / Mirror Save Copy Pill
        val hasPendingPhotoTransform = currentItem != null &&
            !currentItem.isVideo &&
            (ui.photoRotationDeg != 0 || ui.photoMirrorHorizontal)

        AnimatedVisibility(
            visible = ui.chromeVisible && !isInPip && hasPendingPhotoTransform,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 72.dp)
        ) {
            currentItem?.let { item ->
                Surface(
                    color = Color.Black.copy(alpha = 0.82f),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val rotText = if (ui.photoRotationDeg != 0) "${ui.photoRotationDeg}°" else null
                        val mirText = if (ui.photoMirrorHorizontal) {
                            stringResource(R.string.viewer_transform_mirrored)
                        } else {
                            null
                        }
                        Text(
                            text = listOfNotNull(rotText, mirText).joinToString(" • "),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(
                            onClick = {
                                viewModel.saveTransformedPhotoCopy(
                                    item = item,
                                    rotationDegrees = ui.photoRotationDeg,
                                    mirrorHorizontal = ui.photoMirrorHorizontal
                                )
                                ui.photoRotationDeg = 0
                                ui.photoMirrorHorizontal = false
                            }
                        ) {
                            Text(stringResource(R.string.viewer_transform_save_copy), color = Color(0xFFA7FFEB))
                        }
                        TextButton(
                            onClick = {
                                ui.photoRotationDeg = 0
                                ui.photoMirrorHorizontal = false
                            }
                        ) {
                            Text(stringResource(R.string.common_reset), color = Color(0xFFFFD54F))
                        }
                    }
                }
            }
        }

        // Motion Photo Floating Action Pill
        val isActiveMotionPhoto = currentItem != null &&
            !currentItem.isVideo &&
            !hasPendingPhotoTransform &&
            state.motionPhotoUri == currentItem.uri &&
            state.motionPhotoProbe?.isMotionPhoto == true &&
            settings.isFeatureVisible(AppFeature.MOTION_PHOTO_EXTRACTOR)

        AnimatedVisibility(
            visible = ui.chromeVisible && !isInPip && isActiveMotionPhoto,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 72.dp)
        ) {
            currentItem?.let { item ->
                Surface(
                    color = Color.Black.copy(alpha = 0.78f),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MotionPhotosOn,
                            contentDescription = null,
                            tint = Color(0xFFFFD54F),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = stringResource(R.string.viewer_motion_photo_badge),
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(onClick = { viewModel.extractMotionPhotoVideo(item) }) {
                            Text(stringResource(R.string.viewer_motion_extract_video), color = Color(0xFF80D8FF))
                        }
                        TextButton(onClick = { viewModel.saveCleanMotionPhotoStill(item) }) {
                            Text(stringResource(R.string.viewer_motion_save_still), color = Color(0xFFA7FFEB))
                        }
                    }
                }
            }
        }

}
