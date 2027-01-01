package com.danielsapps.suite1337.ui.gallery.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.components.StatusBadgeChip

enum class ViewerPrimaryActionId(val labelRes: Int) {
    CROP(R.string.viewer_primary_crop),
    TRIM_CROP(R.string.viewer_primary_trim_crop),
    PLAY_PAUSE(R.string.player_action_play),
    EDIT(R.string.viewer_primary_edit),
    SHARE(R.string.viewer_primary_share),
    DELETE(R.string.viewer_primary_delete),
    MORE(R.string.viewer_primary_more)
}

enum class ViewerSheetActionId(val labelRes: Int) {
    // Everyday top section
    DEVELOP_RAW(R.string.viewer_action_develop_raw),
    MOVE_TO(R.string.gallery_action_move_to),
    COPY_TO(R.string.gallery_action_copy_to),
    RENAME(R.string.viewer_action_rename),
    REVEAL_IN_EXPLORER(R.string.viewer_action_reveal),
    ROTATE_90(R.string.viewer_action_rotate_90),
    MIRROR_HORIZONTAL(R.string.viewer_action_mirror),
    FILE_INFO_EXIF(R.string.viewer_info_exif_desc),
    FILE_PROPERTIES(R.string.props_sheet_title),

    // Advanced tools & studios (collapsed by default)
    PHOTO_EDIT_STACK(R.string.viewer_action_photo_edit_stack),
    PORTRAIT_STUDIO(R.string.viewer_action_portrait_studio),
    BEST_TAKE_SWAP(R.string.viewer_action_best_take),
    FIND_VISUALLY_SIMILAR(R.string.viewer_action_find_similar),
    MOTION_PHOTO_TOOLS(R.string.viewer_action_motion_photo_tools),
    STICKER_ID_MAKER(R.string.viewer_action_sticker_id_maker),
    SET_RINGTONE(R.string.ringtone_dialog_title),
    CONVERT_FORMAT(R.string.conversion_action_convert_format),
    LAYER_STUDIO(R.string.viewer_action_layer_studio),
    AI_ENHANCER(R.string.viewer_action_ai_enhancer),
    AI_STUDIO(R.string.viewer_action_ai_studio),
    SCAN_DOCUMENT(R.string.viewer_action_scan_document),
    SCAN_QR(R.string.viewer_action_scan_qr),
    COLOR_PICKER(R.string.viewer_action_color_picker),
    STRIP_EXIF(R.string.gallery_action_strip_exif),
    SET_WALLPAPER(R.string.viewer_action_wallpaper),
    SET_FOLDER_COVER(R.string.viewer_action_set_cover),
    SLIDESHOW(R.string.viewer_slideshow_title),
    HISTOGRAM(R.string.hist_toggle_cd),
    PLAY_BACKGROUND_AUDIO(R.string.viewer_play_background_audio_btn),
    CAST_DLNA(R.string.viewer_cast_dlna_label),
    PIP_MODE(R.string.viewer_pip_desc),
    ARCHIVE_PAPERLESS(R.string.viewer_action_archive_paperless),
    FRAME_GRAB(R.string.viewer_action_frame_grab),
    STABILIZE_SUBTITLES(R.string.viewer_action_stabilize_sub),
    AB_LOOP_CONTROLS(R.string.viewer_action_ab_loop_controls),
    MANUAL_DECODER(R.string.viewer_action_manual_decoder),
    MEDIA_REPAIR(R.string.viewer_action_repair),
    OPEN_EXTERNAL_EDITOR(R.string.viewer_action_external_edit)
}

data class ViewerActionCapabilities(
    val isVideo: Boolean,
    val isAudio: Boolean,
    val isRaw: Boolean = false,
    val canShare: Boolean = true,
    val canRevealInExplorer: Boolean = true,
    val canConvertFormat: Boolean = false,
    val canOpenRawLutStudio: Boolean = false,
    val canOpenPhotoEditStack: Boolean = false,
    val canOpenPortraitStudio: Boolean = false,
    val canOpenBestTake: Boolean = false,
    val canOpenLayerStudio: Boolean = false,
    val canOpenAiEnhancer: Boolean = false,
    val canOpenAiStudio: Boolean = false,
    val canScanDocument: Boolean = false,
    val canScanQrAndColor: Boolean = false,
    val canStripExif: Boolean = false,
    val canSlideshow: Boolean = false,
    val canPlayBackgroundAudio: Boolean = false,
    val canCastDlna: Boolean = false,
    val canPip: Boolean = false,
    val canArchivePaperless: Boolean = false,
    val canFrameGrab: Boolean = false,
    val canStabilizeOrSubtitles: Boolean = false,
    val canManualDecoder: Boolean = false,
    val canRepairMedia: Boolean = false
) {
    val isPhoto: Boolean get() = !isVideo && !isAudio
}

data class ViewerActionPartition(
    val primaryBarActions: List<ViewerPrimaryActionId>,
    val everydaySheetActions: List<ViewerSheetActionId>,
    val advancedSheetActions: List<ViewerSheetActionId>,
    val advancedExpandedByDefault: Boolean = false
)

/**
 * Pure-JVM action partitioning builder enforcing:
 * - Strictly `<= 5` fixed primary bottom-bar actions (`Crop, Edit, Share, Delete, More` on photos).
 * - Deduplicated everyday vs. collapsed-by-default Advanced tools & studios.
 * - RAW Develop promoted to everyday ONLY when viewing a RAW/DNG photo.
 */
object ViewerActionsModelBuilder {

    fun buildPartition(caps: ViewerActionCapabilities): ViewerActionPartition {
        val primary = when {
            caps.isPhoto -> buildList {
                add(ViewerPrimaryActionId.CROP)
                add(ViewerPrimaryActionId.EDIT)
                if (caps.canShare) add(ViewerPrimaryActionId.SHARE)
                add(ViewerPrimaryActionId.DELETE)
                add(ViewerPrimaryActionId.MORE)
            }
            caps.isVideo -> buildList {
                add(ViewerPrimaryActionId.TRIM_CROP)
                if (caps.canShare) add(ViewerPrimaryActionId.SHARE)
                add(ViewerPrimaryActionId.DELETE)
                add(ViewerPrimaryActionId.MORE)
            }
            else -> buildList {
                add(ViewerPrimaryActionId.PLAY_PAUSE)
                add(ViewerPrimaryActionId.EDIT)
                if (caps.canShare) add(ViewerPrimaryActionId.SHARE)
                add(ViewerPrimaryActionId.DELETE)
                add(ViewerPrimaryActionId.MORE)
            }
        }

        val everyday = LinkedHashSet<ViewerSheetActionId>()
        if (caps.isPhoto && caps.isRaw && caps.canOpenRawLutStudio) {
            everyday += ViewerSheetActionId.DEVELOP_RAW
        }
        everyday += ViewerSheetActionId.MOVE_TO
        everyday += ViewerSheetActionId.COPY_TO
        everyday += ViewerSheetActionId.RENAME
        if (caps.canRevealInExplorer) everyday += ViewerSheetActionId.REVEAL_IN_EXPLORER
        if (caps.isPhoto) {
            everyday += ViewerSheetActionId.ROTATE_90
            everyday += ViewerSheetActionId.MIRROR_HORIZONTAL
        }
        everyday += ViewerSheetActionId.FILE_INFO_EXIF
        everyday += ViewerSheetActionId.FILE_PROPERTIES

        val advanced = LinkedHashSet<ViewerSheetActionId>()
        if (caps.canConvertFormat) advanced += ViewerSheetActionId.CONVERT_FORMAT
        if (caps.isPhoto) {
            if (caps.canOpenPhotoEditStack) advanced += ViewerSheetActionId.PHOTO_EDIT_STACK
            if (caps.canOpenPortraitStudio) advanced += ViewerSheetActionId.PORTRAIT_STUDIO
            if (caps.canOpenBestTake) advanced += ViewerSheetActionId.BEST_TAKE_SWAP
            advanced += ViewerSheetActionId.FIND_VISUALLY_SIMILAR
            advanced += ViewerSheetActionId.MOTION_PHOTO_TOOLS
            advanced += ViewerSheetActionId.STICKER_ID_MAKER
            if (caps.canOpenLayerStudio) advanced += ViewerSheetActionId.LAYER_STUDIO
            if (!caps.isRaw && caps.canOpenRawLutStudio) advanced += ViewerSheetActionId.DEVELOP_RAW
            if (caps.canOpenAiEnhancer) advanced += ViewerSheetActionId.AI_ENHANCER
            if (caps.canOpenAiStudio) advanced += ViewerSheetActionId.AI_STUDIO
            if (caps.canScanDocument) advanced += ViewerSheetActionId.SCAN_DOCUMENT
            if (caps.canScanQrAndColor) {
                advanced += ViewerSheetActionId.SCAN_QR
                advanced += ViewerSheetActionId.COLOR_PICKER
            }
            if (caps.canStripExif) advanced += ViewerSheetActionId.STRIP_EXIF
            advanced += ViewerSheetActionId.SET_WALLPAPER
        }
        if (caps.isVideo) {
            if (caps.canPlayBackgroundAudio) advanced += ViewerSheetActionId.PLAY_BACKGROUND_AUDIO
            if (caps.canPip) advanced += ViewerSheetActionId.PIP_MODE
            if (caps.canFrameGrab) advanced += ViewerSheetActionId.FRAME_GRAB
            if (caps.canStabilizeOrSubtitles) advanced += ViewerSheetActionId.STABILIZE_SUBTITLES
            advanced += ViewerSheetActionId.AB_LOOP_CONTROLS
        }
        if (caps.isVideo || caps.isAudio) {
            if (caps.isAudio) advanced += ViewerSheetActionId.SET_RINGTONE
            if (caps.canCastDlna) advanced += ViewerSheetActionId.CAST_DLNA
            if (caps.canManualDecoder) advanced += ViewerSheetActionId.MANUAL_DECODER
        }
        advanced += ViewerSheetActionId.SET_FOLDER_COVER
        if (caps.canSlideshow) advanced += ViewerSheetActionId.SLIDESHOW
        if (!caps.isAudio) advanced += ViewerSheetActionId.HISTOGRAM
        if (caps.canArchivePaperless) advanced += ViewerSheetActionId.ARCHIVE_PAPERLESS
        if (caps.canRepairMedia) advanced += ViewerSheetActionId.MEDIA_REPAIR
        advanced += ViewerSheetActionId.OPEN_EXTERNAL_EDITOR

        // Enforce strict deduplication: nothing in everyday repeats inside advanced.
        advanced.removeAll(everyday)

        return ViewerActionPartition(
            primaryBarActions = primary,
            everydaySheetActions = everyday.toList(),
            advancedSheetActions = advanced.toList(),
            advancedExpandedByDefault = false
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerActionsSheet(
    partition: ViewerActionPartition,
    onActionClick: (ViewerSheetActionId) -> Unit,
    onDismiss: () -> Unit
) {
    var advancedExpanded by rememberSaveable { mutableStateOf(partition.advancedExpandedByDefault) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.viewer_actions_sheet_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            partition.everydaySheetActions.forEach { action ->
                ViewerSheetActionRow(
                    icon = iconForViewerSheetAction(action),
                    label = stringResource(action.labelRes),
                    highlighted = action == ViewerSheetActionId.DEVELOP_RAW,
                    onClick = {
                        onDismiss()
                        onActionClick(action)
                    }
                )
            }

            if (partition.advancedSheetActions.isNotEmpty()) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { advancedExpanded = !advancedExpanded }
                        .padding(horizontal = 4.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = stringResource(R.string.viewer_actions_advanced_heading),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    StatusBadgeChip(
                        text = pluralStringResource(
                            R.plurals.viewer_actions_advanced_count,
                            partition.advancedSheetActions.size,
                            partition.advancedSheetActions.size
                        )
                    )
                    Icon(
                        imageVector = if (advancedExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                AnimatedVisibility(visible = advancedExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        partition.advancedSheetActions.forEach { action ->
                            ViewerSheetActionRow(
                                icon = iconForViewerSheetAction(action),
                                label = stringResource(action.labelRes),
                                highlighted = false,
                                onClick = {
                                    onDismiss()
                                    onActionClick(action)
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
private fun ViewerSheetActionRow(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlighted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun iconForViewerSheetAction(action: ViewerSheetActionId): ImageVector = when (action) {
    ViewerSheetActionId.DEVELOP_RAW -> Icons.Default.RawOn
    ViewerSheetActionId.MOVE_TO -> Icons.AutoMirrored.Filled.DriveFileMove
    ViewerSheetActionId.COPY_TO -> Icons.Default.ContentCopy
    ViewerSheetActionId.RENAME -> Icons.Default.DriveFileRenameOutline
    ViewerSheetActionId.REVEAL_IN_EXPLORER -> Icons.Default.FolderOpen
    ViewerSheetActionId.ROTATE_90 -> Icons.AutoMirrored.Filled.RotateRight
    ViewerSheetActionId.MIRROR_HORIZONTAL -> Icons.Default.Flip
    ViewerSheetActionId.FILE_INFO_EXIF -> Icons.Default.Info
    ViewerSheetActionId.FILE_PROPERTIES -> Icons.Default.Info
    ViewerSheetActionId.CONVERT_FORMAT -> Icons.Default.Transform
    ViewerSheetActionId.PHOTO_EDIT_STACK -> Icons.Default.AutoFixHigh
    ViewerSheetActionId.PORTRAIT_STUDIO -> Icons.Default.AutoAwesome
    ViewerSheetActionId.BEST_TAKE_SWAP -> Icons.Default.AutoFixHigh
    ViewerSheetActionId.FIND_VISUALLY_SIMILAR -> Icons.Default.Image
    ViewerSheetActionId.MOTION_PHOTO_TOOLS -> Icons.Default.Slideshow
    ViewerSheetActionId.STICKER_ID_MAKER -> Icons.Default.AutoAwesome
    ViewerSheetActionId.SET_RINGTONE -> Icons.Default.Headphones
    ViewerSheetActionId.LAYER_STUDIO -> Icons.Default.Layers
    ViewerSheetActionId.AI_ENHANCER -> Icons.Default.AutoFixHigh
    ViewerSheetActionId.AI_STUDIO -> Icons.Default.AutoAwesome
    ViewerSheetActionId.SCAN_DOCUMENT -> Icons.Default.DocumentScanner
    ViewerSheetActionId.SCAN_QR -> Icons.Default.QrCodeScanner
    ViewerSheetActionId.COLOR_PICKER -> Icons.Default.Colorize
    ViewerSheetActionId.STRIP_EXIF -> Icons.Default.CleaningServices
    ViewerSheetActionId.SET_WALLPAPER -> Icons.Default.Wallpaper
    ViewerSheetActionId.SET_FOLDER_COVER -> Icons.Default.Image
    ViewerSheetActionId.SLIDESHOW -> Icons.Default.Slideshow
    ViewerSheetActionId.HISTOGRAM -> Icons.Default.BarChart
    ViewerSheetActionId.PLAY_BACKGROUND_AUDIO -> Icons.Default.Headphones
    ViewerSheetActionId.CAST_DLNA -> Icons.Default.Cast
    ViewerSheetActionId.PIP_MODE -> Icons.Default.PictureInPictureAlt
    ViewerSheetActionId.ARCHIVE_PAPERLESS -> Icons.Default.Archive
    ViewerSheetActionId.FRAME_GRAB -> Icons.Default.CameraAlt
    ViewerSheetActionId.STABILIZE_SUBTITLES -> Icons.Default.Subtitles
    ViewerSheetActionId.AB_LOOP_CONTROLS -> Icons.Default.Loop
    ViewerSheetActionId.MANUAL_DECODER -> Icons.Default.Memory
    ViewerSheetActionId.MEDIA_REPAIR -> Icons.Default.Build
    ViewerSheetActionId.OPEN_EXTERNAL_EDITOR -> Icons.AutoMirrored.Filled.OpenInNew
}
