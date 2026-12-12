package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.DocumentScanner
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CropRotate
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import androidx.compose.ui.layout.positionInParent
import com.danielsapps.suite1337.ui.gallery.AlbumTransferAction


@Composable
internal fun androidx.compose.foundation.layout.BoxScope.MediaViewerBottomOverlayBar(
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
        // Bottom Contextual Edit & File Action Bar
        AnimatedVisibility(
            visible = ui.chromeVisible && !isInPip && currentItem != null,
            enter = fadeIn(animationSpec = tween(180)),
            exit = fadeOut(animationSpec = tween(180)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onGloballyPositioned { coords ->
                    ui.bottomActionBarTopY = coords.positionInParent().y
                }
        ) {
            currentItem?.let { item ->
                Surface(
                    color = Color.Black.copy(alpha = 0.78f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onSmartShare != null && settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
                            ViewerActionItem(
                                icon = Icons.Default.Share,
                                label = stringResource(R.string.gallery_action_smart_share),
                                tint = Color(0xFF80D8FF),
                                onClick = {
                                    viewModel.pauseVideo()
                                    onSmartShare(listOf(item.uri))
                                }
                            )
                        }
                        if (onLocalSend != null && settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
                            ViewerActionItem(
                                icon = Icons.Rounded.Wifi,
                                label = stringResource(R.string.localsend_send_action),
                                tint = Color(0xFF80D8FF),
                                onClick = {
                                    viewModel.pauseVideo()
                                    onLocalSend(listOf(item.uri))
                                }
                            )
                        }
                        if (onRevealInExplorer != null && settings.isFeatureVisible(AppFeature.FILE_EXPLORER)) {
                            ViewerActionItem(
                                icon = Icons.Default.FolderOpen,
                                label = stringResource(R.string.viewer_action_reveal),
                                onClick = {
                                    viewModel.pauseVideo()
                                    onRevealInExplorer(item)
                                }
                            )
                        }
                        if (item.isVideo) {
                            if (settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) && settings.backgroundAudioEnabled) {
                                ViewerActionItem(
                                    icon = Icons.Default.Headphones,
                                    label = stringResource(R.string.viewer_play_background_audio_btn),
                                    tint = Color(0xFF80D8FF),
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
                                )
                            }
                            if (dlnaCastController != null && onBuildDlnaCastSpec != null && settings.isFeatureVisible(AppFeature.DLNA_CASTING)) {
                                ViewerActionItem(
                                    icon = Icons.Default.Cast,
                                    label = stringResource(R.string.viewer_cast_dlna_label),
                                    tint = Color(0xFFA7FFEB),
                                    onClick = { ui.showCastSheet = true }
                                )
                            }
                            if (settings.isFeatureVisible(AppFeature.TRIM)) {
                                ViewerActionItem(
                                    icon = Icons.Default.ContentCut,
                                    label = stringResource(R.string.viewer_action_trim_split),
                                    onClick = {
                                        viewModel.pauseVideo()
                                        onEditVideoTrim(item.uri)
                                    }
                                )
                            }
                            if (settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS)) {
                                ViewerActionItem(
                                    icon = Icons.Default.Compress,
                                    label = stringResource(R.string.gallery_action_convert),
                                    onClick = {
                                        viewModel.pauseVideo()
                                        onEditVideoConvert(item.uri)
                                    }
                                )
                            }
                            if (settings.isFeatureVisible(AppFeature.CROP_ROTATE_ASPECT)) {
                                ViewerActionItem(
                                    icon = Icons.Default.CropRotate,
                                    label = stringResource(R.string.viewer_action_transform),
                                    onClick = {
                                        viewModel.pauseVideo()
                                        onEditVideoTransform(item.uri)
                                    }
                                )
                            }
                            if (settings.isFeatureVisible(AppFeature.STABILIZE_VIDEO) || settings.isFeatureVisible(
                                    AppFeature.SUBTITLES)) {
                                ViewerActionItem(
                                    icon = Icons.Default.Subtitles,
                                    label = stringResource(R.string.viewer_action_stabilize_sub),
                                    onClick = {
                                        viewModel.pauseVideo()
                                        onEditVideoPower(item.uri)
                                    }
                                )
                            }
                            if (settings.isFeatureVisible(AppFeature.FRAME_GRAB)) {
                                ViewerActionItem(
                                    icon = Icons.Default.CameraAlt,
                                    label = stringResource(R.string.viewer_action_frame_grab),
                                    onClick = {
                                        viewModel.pauseVideo()
                                        onEditVideoFrameGrab(item.uri)
                                    }
                                )
                            }
                        } else if (item.isAudio) {
                            ViewerActionItem(
                                icon = if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                label = stringResource(
                                    if (playerState.isPlaying) R.string.player_action_pause else R.string.player_action_play
                                ),
                                onClick = viewModel::togglePlayPause
                            )
                        } else {
                            ViewerActionItem(
                                icon = Icons.AutoMirrored.Filled.RotateRight,
                                label = stringResource(R.string.viewer_action_rotate_90),
                                onClick = { ui.photoRotationDeg = (ui.photoRotationDeg + 90) % 360 }
                            )
                            ViewerActionItem(
                                icon = Icons.Default.Flip,
                                label = stringResource(R.string.viewer_action_mirror),
                                tint = if (ui.photoMirrorHorizontal) Color(0xFF80D8FF) else Color.White,
                                onClick = { ui.photoMirrorHorizontal = !ui.photoMirrorHorizontal }
                            )
                            ViewerActionItem(
                                icon = Icons.Default.Wallpaper,
                                label = stringResource(R.string.viewer_action_wallpaper),
                                onClick = { launchWallpaperPicker(item) }
                            )
                            if (settings.isFeatureVisible(AppFeature.COLOR_QR_TOOLS)) {
                                ViewerActionItem(
                                    icon = Icons.Default.QrCodeScanner,
                                    label = stringResource(R.string.viewer_action_scan_qr),
                                    tint = Color(0xFF80D8FF),
                                    onClick = { viewModel.scanQrBarcode(item) }
                                )
                                if (onOpenColorPicker != null) {
                                    ViewerActionItem(
                                        icon = Icons.Default.Colorize,
                                        label = stringResource(R.string.viewer_action_color_picker),
                                        onClick = { onOpenColorPicker(item.uri) }
                                    )
                                }
                            }
                            if (onScanAsDocument != null && DocumentHandoffPolicy.canScanAsDocument(item, settings)) {
                                ViewerActionItem(
                                    icon = Icons.Default.DocumentScanner,
                                    label = stringResource(R.string.viewer_action_scan_document),
                                    tint = Color(0xFFB9F6CA),
                                    onClick = { onScanAsDocument(item.uri) }
                                )
                            }
                            if (onOpenRawLutStudio != null && settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO)) {
                                ViewerActionItem(
                                    icon = Icons.Default.RawOn,
                                    label = stringResource(R.string.viewer_action_develop_raw),
                                    tint = Color(0xFFFFE082),
                                    onClick = { onOpenRawLutStudio(item.uri) }
                                )
                            }
                            if (onOpenLayerStudio != null && settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO)) {
                                ViewerActionItem(
                                    icon = Icons.Default.Layers,
                                    label = stringResource(R.string.viewer_action_layer_studio),
                                    tint = Color(0xFFA7FFEB),
                                    onClick = { onOpenLayerStudio(item.uri) }
                                )
                            }
                            if (onOpenLocalAiStudio != null && (
                                    settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER) ||
                                        settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER) ||
                                        settings.isFeatureVisible(AppFeature.LOCAL_AI_UPSCALER_FACE) ||
                                        settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR) ||
                                        settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
                                )
                            ) {
                                ViewerActionItem(
                                    icon = Icons.Default.AutoAwesome,
                                    label = stringResource(R.string.viewer_action_ai_studio),
                                    tint = Color(0xFFFFD54F),
                                    onClick = { onOpenLocalAiStudio(item.uri) }
                                )
                            }
                            if (onOpenInAiEnhancer != null && settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                                ViewerActionItem(
                                    icon = Icons.Default.AutoFixHigh,
                                    label = stringResource(R.string.viewer_action_ai_enhancer),
                                    tint = Color(0xFF80D8FF),
                                    onClick = { onOpenInAiEnhancer(item.uri) }
                                )
                            }
                            if (settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                                ViewerActionItem(
                                    icon = Icons.Default.Transform,
                                    label = stringResource(R.string.gallery_action_convert),
                                    onClick = { onEditPhotoConvert(item.uri) }
                                )
                                ViewerActionItem(
                                    icon = Icons.Default.CropRotate,
                                    label = stringResource(R.string.viewer_action_crop_frame),
                                    onClick = { onEditPhotoFrame(item.uri) }
                                )
                                ViewerActionItem(
                                    icon = Icons.Default.CleaningServices,
                                    label = stringResource(R.string.gallery_action_strip_exif),
                                    onClick = { onEditPhotoStripExif(item.uri) }
                                )
                            }
                        }

                        val bottomConvLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                        val bottomConvRef = remember(item) {
                            com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.fromGalleryMediaItem(item)
                        }
                        if (bottomConvLauncher != null &&
                            com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(bottomConvRef), settings)
                        ) {
                            ViewerActionItem(
                                icon = Icons.Default.Transform,
                                label = stringResource(R.string.conversion_action_convert_format),
                                tint = Color(0xFFB9F6CA),
                                onClick = {
                                    viewModel.pauseVideo()
                                    bottomConvLauncher(listOf(bottomConvRef))
                                }
                            )
                        }
                        if (onArchiveToPaperless != null && DocumentHandoffPolicy.paperlessUploadMime(item) != null) {
                            ViewerActionItem(
                                icon = Icons.Default.Archive,
                                label = stringResource(R.string.viewer_action_archive_paperless),
                                tint = Color(0xFFB9F6CA),
                                onClick = { onArchiveToPaperless(item) }
                            )
                        }

                        ViewerActionItem(
                            icon = Icons.AutoMirrored.Filled.OpenInNew,
                            label = stringResource(R.string.viewer_action_external_edit),
                            onClick = { launchExternalEditor(item) }
                        )

                        ViewerActionItem(
                            icon = Icons.Default.Image,
                            label = stringResource(R.string.viewer_action_set_cover),
                            onClick = { viewModel.setAsFolderCover(item) }
                        )

                        if (onTryRepairUri != null && settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)) {
                            ViewerActionItem(
                                icon = Icons.Default.Build,
                                label = stringResource(R.string.viewer_action_repair),
                                tint = Color(0xFFFFD54F),
                                onClick = {
                                    viewModel.pauseVideo()
                                    onTryRepairUri(item.uri)
                                }
                            )
                        }

                        ViewerActionItem(
                            icon = Icons.AutoMirrored.Filled.DriveFileMove,
                            label = stringResource(R.string.gallery_action_move_to),
                            onClick = { ui.activeAlbumAction = AlbumTransferAction.MOVE }
                        )
                        ViewerActionItem(
                            icon = Icons.Default.ContentCopy,
                            label = stringResource(R.string.gallery_action_copy_to),
                            onClick = { ui.activeAlbumAction = AlbumTransferAction.COPY }
                        )
                        ViewerActionItem(
                            icon = Icons.Default.Delete,
                            label = stringResource(
                                if (settings.isRecycleBinActive) {
                                    R.string.gallery_action_move_to_bin_short
                                } else {
                                    R.string.gallery_action_delete_short
                                }
                            ),
                            tint = Color(0xFFFF6B6B),
                            onClick = { ui.showDeleteDialog = true }
                        )
                    }
                }
            }
        }

}
