package com.danielsapps.suite1337.ui.gallery

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BrandingWatermark
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesomeMosaic
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.ViewCarousel
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.rememberSuiteModalBottomSheetState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GalleryMultiSelectBar(
    selectedItems: List<GalleryMediaItem>,
    settings: AppSettings = AppSettings(),
    onComparePhotos: (() -> Unit)? = null,
    onToggleFavorite: (() -> Unit)? = null,
    onSmartShare: (() -> Unit)? = null,
    onLocalSend: (() -> Unit)? = null,
    /** Provided only while Paperless-ngx is enabled + credentialed + not hidden. */
    onArchiveToPaperless: (() -> Unit)? = null,
    onScanAsDocument: (() -> Unit)? = null,
    onBatchRename: (() -> Unit)? = null,
    onMoveTo: () -> Unit,
    onCopyTo: () -> Unit,
    onBatchConvert: () -> Unit,
    onBatchCompress: () -> Unit,
    onStripExif: () -> Unit,
    onMergeVideos: () -> Unit,
    onCreateSlideshow: () -> Unit,
    onCreateCollage: (() -> Unit)? = null,
    onStitchPhotos: (() -> Unit)? = null,
    onWatermarkPhotos: (() -> Unit)? = null,
    onAiEnhancePhotos: (() -> Unit)? = null,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val photoCount = selectedItems.count { it.isImage }
    val hasPhotos = photoCount > 0
    val videoCount = selectedItems.count { it.isVideo }
    val mergeableCount = selectedItems.count { it.isVideo || it.isAudio }
    val canCompare = onComparePhotos != null && photoCount in 2..4 && settings.isFeatureVisible(
        AppFeature.PHOTO_QUICK_COMPARE
    )
    val canCollage = onCreateCollage != null && photoCount in 2..10 && settings.isFeatureVisible(
        AppFeature.COLLAGE_MAKER
    )
    val canStitch = onStitchPhotos != null && photoCount >= 2 && settings.isFeatureVisible(
        AppFeature.IMAGE_STITCH_SPLIT
    )
    val canWatermark = onWatermarkPhotos != null && hasPhotos && settings.isFeatureVisible(
        AppFeature.BATCH_WATERMARK_BORDER
    )
    val canArchiveToPaperless = onArchiveToPaperless != null &&
        DocumentHandoffPolicy.archivableToPaperless(selectedItems).isNotEmpty()
    val canScanDocument = onScanAsDocument != null &&
        DocumentHandoffPolicy.scannableItems(selectedItems, settings).isNotEmpty()

    var showMoreActionsSheet by remember { mutableStateOf(false) }

    Surface(
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MultiSelectActionButton(
                icon = Icons.Default.ContentCopy,
                label = stringResource(R.string.gallery_action_copy_short),
                onClick = onCopyTo
            )
            MultiSelectActionButton(
                icon = Icons.AutoMirrored.Filled.DriveFileMove,
                label = stringResource(R.string.gallery_action_move_short),
                onClick = onMoveTo
            )
            if (onSmartShare != null && settings.isFeatureVisible(AppFeature.SMART_SHARE)) {
                MultiSelectActionButton(
                    icon = Icons.Default.Share,
                    label = stringResource(R.string.gallery_action_share_short),
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = onSmartShare
                )
            }
            MultiSelectActionButton(
                icon = Icons.Default.Delete,
                label = stringResource(
                    if (settings.isRecycleBinActive) {
                        R.string.gallery_action_move_to_bin_short
                    } else {
                        R.string.gallery_action_delete_short
                    }
                ),
                tint = MaterialTheme.colorScheme.error,
                onClick = onDelete
            )
            MultiSelectActionButton(
                icon = Icons.Default.MoreHoriz,
                label = stringResource(R.string.gallery_action_more_actions),
                onClick = { showMoreActionsSheet = true }
            )
        }
    }

    if (showMoreActionsSheet) {
        val sheetState = rememberSuiteModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showMoreActionsSheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.gallery_action_more_actions),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                if (canCompare) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Compare,
                        label = stringResource(R.string.gallery_action_compare),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onComparePhotos?.invoke()
                        }
                    )
                }
                if (onToggleFavorite != null) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Favorite,
                        label = stringResource(R.string.gallery_action_favorite),
                        tint = Color(0xFFFF5252),
                        onClick = {
                            showMoreActionsSheet = false
                            onToggleFavorite()
                        }
                    )
                }
                if ((hasPhotos && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) ||
                    (videoCount > 0 && settings.isFeatureVisible(AppFeature.CONVERT_COMPRESS))
                ) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Transform,
                        label = stringResource(R.string.gallery_action_convert),
                        onClick = {
                            showMoreActionsSheet = false
                            onBatchConvert()
                        }
                    )
                    MoreActionSheetRow(
                        icon = Icons.Default.Compress,
                        label = stringResource(R.string.gallery_action_compress),
                        onClick = {
                            showMoreActionsSheet = false
                            onBatchCompress()
                        }
                    )
                }
                if (onLocalSend != null && settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)) {
                    MoreActionSheetRow(
                        icon = Icons.Rounded.Wifi,
                        label = stringResource(R.string.localsend_send_action),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onLocalSend()
                        }
                    )
                }
                val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                val selectedConversionRefs = remember(selectedItems) {
                    selectedItems.map(com.danielsapps.suite1337.core.conversion.FormatConversionRegistry::fromGalleryMediaItem)
                }
                if (conversionLauncher != null &&
                    com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(
                        selectedConversionRefs,
                        settings
                    )
                ) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Transform,
                        label = stringResource(R.string.conversion_action_convert_format),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            conversionLauncher(selectedConversionRefs)
                        }
                    )
                }
                val batchLookLauncher = com.danielsapps.suite1337.ui.studio.photo.stack.LocalBatchApplyLookLauncher.current
                if (hasPhotos && batchLookLauncher != null && settings.isFeatureVisible(AppFeature.PHOTO_EDIT_STACK)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.AutoFixHigh,
                        label = stringResource(R.string.pstack_batch_look_action),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            val targets = selectedItems.filter { it.isImage }.map { item ->
                                com.danielsapps.suite1337.core.studio.photo.stack.BatchLookTarget(
                                    uriString = item.uri.toString(),
                                    displayName = item.displayName,
                                    extension = item.extension,
                                    mimeType = item.mimeType,
                                    sizeBytes = item.sizeBytes
                                )
                            }
                            batchLookLauncher(targets)
                        }
                    )
                }
                val portraitStudioLauncher = com.danielsapps.suite1337.ui.studio.portrait.LocalPortraitStudioLauncher.current
                if (photoCount == 1 && portraitStudioLauncher != null && settings.isFeatureVisible(AppFeature.PORTRAIT_RELIGHT_STUDIO)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.AutoFixHigh,
                        label = stringResource(R.string.viewer_action_portrait_studio),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            selectedItems.firstOrNull { it.isImage }?.let { portraitStudioLauncher(it.uri) }
                        }
                    )
                }
                val bestTakeLauncher = com.danielsapps.suite1337.ui.studio.portrait.LocalBestTakeLauncher.current
                if (photoCount in 2..8 && bestTakeLauncher != null && settings.isFeatureVisible(AppFeature.BEST_TAKE_SWAP)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.AutoAwesomeMosaic,
                        label = stringResource(R.string.viewer_action_best_take),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            bestTakeLauncher(selectedItems.filter { it.isImage }.map { it.uri })
                        }
                    )
                }
                if (onBatchRename != null && settings.isFeatureVisible(AppFeature.BATCH_RENAME)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.DriveFileRenameOutline,
                        label = stringResource(R.string.gallery_action_rename_date),
                        onClick = {
                            showMoreActionsSheet = false
                            onBatchRename()
                        }
                    )
                }
                if (hasPhotos && settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.CleaningServices,
                        label = stringResource(R.string.gallery_action_strip_exif),
                        onClick = {
                            showMoreActionsSheet = false
                            onStripExif()
                        }
                    )
                }
                if (canScanDocument) {
                    MoreActionSheetRow(
                        icon = Icons.Default.DocumentScanner,
                        label = stringResource(R.string.gallery_action_scan_document),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onScanAsDocument?.invoke()
                        }
                    )
                }
                if (canArchiveToPaperless) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Archive,
                        label = stringResource(R.string.gallery_action_archive_paperless),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onArchiveToPaperless?.invoke()
                        }
                    )
                }
                if (hasPhotos && onAiEnhancePhotos != null && settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.AutoFixHigh,
                        label = stringResource(R.string.gallery_action_ai_enhance),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onAiEnhancePhotos()
                        }
                    )
                }
                if (canCollage) {
                    MoreActionSheetRow(
                        icon = Icons.Default.AutoAwesomeMosaic,
                        label = stringResource(R.string.gallery_action_collage),
                        tint = MaterialTheme.colorScheme.primary,
                        onClick = {
                            showMoreActionsSheet = false
                            onCreateCollage?.invoke()
                        }
                    )
                }
                if (canStitch) {
                    MoreActionSheetRow(
                        icon = Icons.Default.ViewCarousel,
                        label = stringResource(R.string.gallery_action_stitch),
                        onClick = {
                            showMoreActionsSheet = false
                            onStitchPhotos?.invoke()
                        }
                    )
                }
                if (canWatermark) {
                    MoreActionSheetRow(
                        icon = Icons.AutoMirrored.Filled.BrandingWatermark,
                        label = stringResource(R.string.gallery_action_watermark),
                        onClick = {
                            showMoreActionsSheet = false
                            onWatermarkPhotos?.invoke()
                        }
                    )
                }
                if (hasPhotos && settings.isFeatureVisible(AppFeature.PHOTO_SLIDESHOW)) {
                    MoreActionSheetRow(
                        icon = Icons.Default.Slideshow,
                        label = stringResource(R.string.gallery_action_slideshow),
                        onClick = {
                            showMoreActionsSheet = false
                            onCreateSlideshow()
                        }
                    )
                }
                if (mergeableCount >= 2 && settings.isFeatureVisible(AppFeature.MERGE)) {
                    MoreActionSheetRow(
                        icon = Icons.AutoMirrored.Filled.MergeType,
                        label = stringResource(R.string.gallery_action_merge),
                        onClick = {
                            showMoreActionsSheet = false
                            onMergeVideos()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun MultiSelectActionButton(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun MoreActionSheetRow(
    icon: ImageVector,
    label: String,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint)
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = tint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}
