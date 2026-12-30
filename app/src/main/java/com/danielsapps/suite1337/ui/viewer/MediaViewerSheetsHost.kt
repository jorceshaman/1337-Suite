package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.remote.dlna.DlnaCastSheet
import com.danielsapps.suite1337.ui.gallery.AlbumTransferAction
import kotlinx.coroutines.launch


@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun MediaViewerSheetsHost(
    ui: MediaViewerOverlayUiState,
    state: MediaViewerUiState,
    playerState: HybridPlayerState,
    settings: AppSettings,
    currentItem: GalleryMediaItem?,
    viewModel: MediaViewerViewModel,
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    dlnaCastController: DlnaCastSessionController?,
    onBuildDlnaCastSpec: ((GalleryMediaItem, Long) -> DlnaCastMediaSpec)?,
    onOpenAutoTaggerModels: (() -> Unit)?,
    onOpenVisionAiStudio: ((Uri, String?) -> Unit)?,
    onOpenFullInspector: (Uri) -> Unit,
    resources: android.content.res.Resources,
    snackbarHostState: SnackbarHostState,
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry?,
    onEditPhotoStripExif: (Uri) -> Unit,
    openInfoForCurrent: () -> Unit = {},
    onRevealInExplorer: ((GalleryMediaItem) -> Unit)? = null,
    onOpenLayerStudio: ((Uri) -> Unit)? = null,
    onOpenRawLutStudio: ((Uri) -> Unit)? = null,
    onOpenColorPicker: ((Uri) -> Unit)? = null,
    onArchiveToPaperless: ((GalleryMediaItem) -> Unit)? = null,
    onScanAsDocument: ((Uri) -> Unit)? = null,
    onOpenLocalAiStudio: ((Uri) -> Unit)? = null,
    onOpenInAiEnhancer: ((Uri) -> Unit)? = null,
    onEditVideoPower: ((Uri) -> Unit)? = null,
    onEditVideoFrameGrab: ((Uri) -> Unit)? = null,
    onTryRepairUri: ((Uri) -> Unit)? = null,
    onPlayAsBackgroundAudio: ((GalleryMediaItem, Long, Float) -> Unit)? = null,
    launchWallpaperPicker: ((GalleryMediaItem) -> Unit)? = null,
    launchExternalEditor: ((GalleryMediaItem) -> Unit)? = null
) {
    // Root Explorer-style File Properties & Checksums Sheet
    if (ui.showPropertiesSheet && currentItem != null) {
        val localFile = currentItem.uri.takeIf { it.scheme == "file" }?.path?.let { java.io.File(it) }
        val node = com.danielsapps.suite1337.core.explorer.fs.ExplorerNode(
            mountId = currentItem.bucketId,
            providerType = if (localFile != null) {
                com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.LOCAL_DIRECT
            } else {
                com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType.SAF_TREE
            },
            path = localFile?.absolutePath ?: currentItem.uri.toString(),
            name = currentItem.displayName,
            kind = com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind.FILE,
            sizeBytes = currentItem.sizeBytes,
            lastModifiedMs = currentItem.dateModifiedSec * 1000L,
            mimeType = currentItem.mimeType,
            extension = currentItem.extension,
            uriString = currentItem.uri.toString(),
            isHidden = currentItem.isHiddenFile
        )
        com.danielsapps.suite1337.ui.explorer.StandaloneFilePropertiesSheet(
            node = node,
            mountRegistry = mountRegistry,
            onDismiss = { ui.showPropertiesSheet = false }
        )
    }

    // EXIF, Codec & Room AI Tag Inspector Sheet
    if (ui.showInfoSheet && currentItem != null) {
        MediaInfoSheet(
            item = currentItem,
            metadata = state.activeMetadata,
            isLoadingMetadata = state.isLoadingMetadata,
            tags = state.activeTags,
            isAutoTaggerInstalled = state.isAutoTaggerInstalled,
            isAutoTagging = state.isAutoTagging,
            onAutoTagPhoto = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)) {
                { viewModel.autoTagPhoto(currentItem) }
            } else null,
            onOpenAutoTaggerModels = if (settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) &&
                settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)
            ) {
                onOpenAutoTaggerModels?.let { openModels ->
                    {
                        ui.showInfoSheet = false
                        openModels()
                    }
                }
            } else null,
            onStripMetadata = if (settings.isFeatureVisible(AppFeature.BATCH_IMAGE)) {
                {
                    ui.showInfoSheet = false
                    onEditPhotoStripExif(currentItem.uri)
                }
            } else null,
            onUpdateExifDateTime = { newMs ->
                viewModel.updateExifDateTime(currentItem, newMs)
            },
            onAddTag = { tag ->
                viewModel.addMediaTag(currentItem, tag)
            },
            onRemoveTag = { tag ->
                viewModel.removeMediaTag(currentItem, tag)
            },
            onOpenFullInspector = if (settings.isFeatureVisible(AppFeature.INSPECTOR)) {
                {
                    ui.showInfoSheet = false
                    onOpenFullInspector(currentItem.uri)
                }
            } else null,
            aiCaption = state.activeAiCache?.resolvedAiCaption(),
            aiOcrText = state.activeAiCache?.resolvedAiOcrText(),
            onOpenVisionAiStudio = onOpenVisionAiStudio?.let { openVision ->
                {
                    ui.showInfoSheet = false
                    openVision(currentItem.uri, currentItem.bucketId)
                }
            },
            onDismiss = { ui.showInfoSheet = false }
        )
    }

    // In-Player Audio & Subtitle Track Switcher Sheet
    if (ui.showTrackSheet) {
        ModalBottomSheet(onDismissRequest = { ui.showTrackSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.viewer_tracks_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = stringResource(R.string.viewer_tracks_audio_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (playerState.audioTracks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.viewer_tracks_audio_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    playerState.audioTracks.forEach { track ->
                        TrackOptionRow(
                            label = track.label,
                            selected = track.isSelected,
                            onClick = {
                                viewModel.selectAudioTrack(track)
                                ui.showTrackSheet = false
                            }
                        )
                    }
                }

                HorizontalDivider()

                Text(
                    text = stringResource(R.string.viewer_tracks_subtitle_heading),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                val anySubSelected = playerState.subtitleTracks.any { it.isSelected }
                TrackOptionRow(
                    label = stringResource(R.string.viewer_tracks_subtitles_off),
                    selected = !anySubSelected,
                    onClick = {
                        viewModel.selectSubtitleTrack(null)
                        ui.showTrackSheet = false
                    }
                )
                if (playerState.subtitleTracks.isEmpty()) {
                    Text(
                        text = stringResource(R.string.viewer_tracks_subtitles_empty),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    playerState.subtitleTracks.forEach { track ->
                        TrackOptionRow(
                            label = track.label,
                            selected = track.isSelected,
                            onClick = {
                                viewModel.selectSubtitleTrack(track)
                                ui.showTrackSheet = false
                            }
                        )
                    }
                }
            }
        }
    }

    // Slideshow Configuration Sheet
    if (ui.showSlideshowSheet) {
        ModalBottomSheet(onDismissRequest = { ui.showSlideshowSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.viewer_slideshow_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = stringResource(R.string.viewer_slideshow_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text(
                    text = stringResource(R.string.viewer_slideshow_interval),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(2, 3, 5, 10).forEach { sec ->
                        FilterChip(
                            selected = ui.slideshowIntervalSec == sec,
                            onClick = { ui.slideshowIntervalSec = sec },
                            label = { Text(stringResource(R.string.viewer_slideshow_seconds_chip, sec)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Repeat, contentDescription = null)
                        Text(
                            stringResource(R.string.viewer_slideshow_loop_switch),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    SuiteSwitch(checked = ui.slideshowLoop, onCheckedChange = { ui.slideshowLoop = it })
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Shuffle, contentDescription = null)
                        Text(
                            stringResource(R.string.viewer_slideshow_shuffle_switch),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    SuiteSwitch(checked = ui.slideshowShuffle, onCheckedChange = { ui.slideshowShuffle = it })
                }

                Button(
                    onClick = {
                        ui.showSlideshowSheet = false
                        ui.slideshowActive = true
                        ui.chromeVisible = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Slideshow, contentDescription = null)
                    Text(
                        stringResource(R.string.viewer_slideshow_start_btn),
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
        }
    }

    if (ui.showCastSheet && dlnaCastController != null && onBuildDlnaCastSpec != null && currentItem != null) {
        DlnaCastSheet(
            controller = dlnaCastController,
            mediaSpecProvider = { onBuildDlnaCastSpec(currentItem, playerState.positionMs) },
            onDismiss = { ui.showCastSheet = false },
            onCastStartedPauseLocal = { viewModel.pauseVideo() }
        )
    }

    // Decoded QR / Barcode Result Sheet (ZXing Core offline scan)
    state.qrScanResult?.let { scan ->
        ModalBottomSheet(onDismissRequest = viewModel::clearQrScanResult) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = stringResource(R.string.viewer_qr_detected_title, scan.formatName),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (scan.isWifi && !scan.wifiSsid.isNullOrBlank()) {
                            Text(
                                text = stringResource(R.string.viewer_qr_wifi_network, scan.wifiSsid),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (!scan.wifiPassword.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.viewer_qr_wifi_password, scan.wifiPassword),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                        Text(
                            text = scan.rawText,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(
                                ClipData.newPlainText(resources.getString(R.string.viewer_qr_clip_label), scan.rawText)
                            )
                            viewModel.clearQrScanResult()
                            scope.launch {
                                snackbarHostState.showSnackbar(resources.getString(R.string.viewer_qr_copied_text))
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null)
                        Text(stringResource(R.string.viewer_qr_copy_text), modifier = Modifier.padding(start = 6.dp))
                    }

                    if (scan.isUrl) {
                        OutlinedButton(
                            onClick = {
                                val normalized = if (scan.rawText.startsWith("http://", ignoreCase = true) ||
                                    scan.rawText.startsWith("https://", ignoreCase = true)
                                ) {
                                    scan.rawText
                                } else {
                                    "https://${scan.rawText}"
                                }
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(normalized)))
                                }.onFailure {
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            resources.getString(R.string.viewer_qr_open_link_error)
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                            Text(stringResource(R.string.viewer_qr_open_link), modifier = Modifier.padding(start = 6.dp))
                        }
                    }

                    if (scan.isWifi && !scan.wifiPassword.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                cm?.setPrimaryClip(
                                    ClipData.newPlainText(
                                        resources.getString(R.string.viewer_qr_wifi_clip_label),
                                        scan.wifiPassword
                                    )
                                )
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        resources.getString(R.string.viewer_qr_copied_wifi_pw)
                                    )
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.viewer_qr_copy_wifi_pw))
                        }
                    }
                }
            }
        }
    }

    // Unrestricted Move / Copy Folder Picker
    ui.activeAlbumAction?.let { action ->
        currentItem?.let { item ->
            com.danielsapps.suite1337.ui.gallery.UniversalStorageFolderPickerSheet(
                action = action,
                itemCount = 1,
                mountRegistry = mountRegistry,
                initialShowHidden = settings.showHiddenFolders,
                onSelectDestination = { destination ->
                    ui.activeAlbumAction = null
                    when (action) {
                        AlbumTransferAction.COPY -> viewModel.copyItemToDestination(item, destination)
                        AlbumTransferAction.MOVE -> viewModel.moveItemToDestination(item, destination)
                    }
                },
                onDismiss = { ui.activeAlbumAction = null }
            )
        }
    }

    if (ui.showDeleteDialog && currentItem != null) {
        AlertDialog(
            onDismissRequest = { ui.showDeleteDialog = false },
            title = {
                Text(
                    stringResource(
                        if (settings.isRecycleBinActive) {
                            R.string.viewer_delete_recycle_title
                        } else {
                            R.string.viewer_delete_permanent_title
                        },
                        currentItem.displayName
                    )
                )
            },
            text = {
                Text(
                    if (settings.isRecycleBinActive) {
                        stringResource(
                            R.string.viewer_delete_recycle_body,
                            pluralStringResource(
                                R.plurals.common_days_count,
                                settings.recycleBinRetentionDays,
                                settings.recycleBinRetentionDays
                            )
                        )
                    } else {
                        stringResource(R.string.viewer_delete_permanent_body)
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        ui.showDeleteDialog = false
                        viewModel.deleteItem(currentItem)
                    }
                ) {
                    Text(
                        stringResource(
                            if (settings.isRecycleBinActive) {
                                R.string.common_move_to_recycle_bin
                            } else {
                                R.string.gallery_delete_permanently
                            }
                        ),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { ui.showDeleteDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (ui.showActionsSheet && currentItem != null) {
        val convLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
        val convRef = androidx.compose.runtime.remember(currentItem) {
            com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.fromGalleryMediaItem(currentItem)
        }
        val canConvert = convLauncher != null &&
            com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(convRef), settings)
        val pipHost = com.danielsapps.suite1337.LocalPipHostController.current
        val extLower = currentItem.extension.lowercase(java.util.Locale.US)
        val isRaw = com.danielsapps.suite1337.core.media.MediaFormatRegistry
            .resolve(extension = currentItem.extension, mimeType = currentItem.mimeType)
            ?.imageCategory == com.danielsapps.suite1337.core.media.ImageCategory.RAW ||
            extLower in setOf("dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "pef", "srw")
        val caps = com.danielsapps.suite1337.ui.gallery.viewer.ViewerActionCapabilities(
            isVideo = currentItem.isVideo,
            isAudio = currentItem.isAudio,
            isRaw = isRaw,
            canShare = settings.isFeatureVisible(AppFeature.SMART_SHARE),
            canRevealInExplorer = onRevealInExplorer != null && settings.isFeatureVisible(AppFeature.FILE_EXPLORER),
            canConvertFormat = canConvert,
            canOpenRawLutStudio = onOpenRawLutStudio != null && settings.isFeatureVisible(AppFeature.RAW_LUT_STUDIO),
            canOpenLayerStudio = onOpenLayerStudio != null && settings.isFeatureVisible(AppFeature.LAYER_COLLAGE_STUDIO),
            canOpenAiEnhancer = onOpenInAiEnhancer != null && settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER),
            canOpenAiStudio = onOpenLocalAiStudio != null && (
                settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER) ||
                    settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER) ||
                    settings.isFeatureVisible(AppFeature.LOCAL_AI_UPSCALER_FACE) ||
                    settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR) ||
                    settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
                ),
            canScanDocument = onScanAsDocument != null &&
                com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy.canScanAsDocument(currentItem, settings),
            canScanQrAndColor = settings.isFeatureVisible(AppFeature.COLOR_QR_TOOLS),
            canStripExif = settings.isFeatureVisible(AppFeature.BATCH_IMAGE),
            canSlideshow = state.items.size > 1,
            canPlayBackgroundAudio = settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) && settings.backgroundAudioEnabled,
            canCastDlna = dlnaCastController != null && onBuildDlnaCastSpec != null && settings.isFeatureVisible(AppFeature.DLNA_CASTING),
            canPip = pipHost != null && settings.isFeatureVisible(AppFeature.PIP_PLAYBACK),
            canArchivePaperless = onArchiveToPaperless != null &&
                com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy.paperlessUploadMime(currentItem) != null,
            canFrameGrab = onEditVideoFrameGrab != null && settings.isFeatureVisible(AppFeature.FRAME_GRAB),
            canStabilizeOrSubtitles = onEditVideoPower != null && (
                settings.isFeatureVisible(AppFeature.STABILIZE_VIDEO) || settings.isFeatureVisible(AppFeature.SUBTITLES)
                ),
            canManualDecoder = settings.isFeatureVisible(AppFeature.MANUAL_DECODER_OVERRIDE),
            canRepairMedia = onTryRepairUri != null && settings.isFeatureVisible(AppFeature.MEDIA_REPAIR)
        )
        val partition = androidx.compose.runtime.remember(caps) {
            com.danielsapps.suite1337.ui.gallery.viewer.ViewerActionsModelBuilder.buildPartition(caps)
        }
        com.danielsapps.suite1337.ui.gallery.viewer.ViewerActionsSheet(
            partition = partition,
            onDismiss = { ui.showActionsSheet = false },
            onActionClick = { actionId ->
                when (actionId) {
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.MOVE_TO -> ui.activeAlbumAction = AlbumTransferAction.MOVE
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.COPY_TO -> ui.activeAlbumAction = AlbumTransferAction.COPY
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.RENAME -> ui.showRenameDialog = true
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.REVEAL_IN_EXPLORER -> {
                        viewModel.pauseVideo(); onRevealInExplorer?.invoke(currentItem)
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.ROTATE_90 -> ui.photoRotationDeg = (ui.photoRotationDeg + 90) % 360
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.MIRROR_HORIZONTAL -> ui.photoMirrorHorizontal = !ui.photoMirrorHorizontal
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.FILE_INFO_EXIF -> openInfoForCurrent()
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.FILE_PROPERTIES -> ui.showPropertiesSheet = true
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.CONVERT_FORMAT -> {
                        viewModel.pauseVideo(); convLauncher?.invoke(listOf(convRef))
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.DEVELOP_RAW -> onOpenRawLutStudio?.invoke(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.LAYER_STUDIO -> onOpenLayerStudio?.invoke(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.AI_ENHANCER -> onOpenInAiEnhancer?.invoke(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.AI_STUDIO -> onOpenLocalAiStudio?.invoke(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.SCAN_DOCUMENT -> onScanAsDocument?.invoke(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.SCAN_QR -> viewModel.scanQrBarcode(currentItem)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.COLOR_PICKER -> onOpenColorPicker?.invoke(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.STRIP_EXIF -> onEditPhotoStripExif(currentItem.uri)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.SET_WALLPAPER -> launchWallpaperPicker?.invoke(currentItem)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.SET_FOLDER_COVER -> viewModel.setAsFolderCover(currentItem)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.SLIDESHOW -> {
                        if (ui.slideshowActive) ui.slideshowActive = false else ui.showSlideshowSheet = true
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.HISTOGRAM -> ui.showHistogram = !ui.showHistogram
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.PLAY_BACKGROUND_AUDIO -> {
                        val pos = viewModel.releaseVideoForBackgroundAudioHandoff()
                        if (onPlayAsBackgroundAudio != null) onPlayAsBackgroundAudio(currentItem, pos, playerState.playbackSpeed)
                        else com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService.startBackgroundPlayback(
                            context, currentItem.uri, currentItem.displayName, pos
                        )
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.CAST_DLNA -> ui.showCastSheet = true
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.PIP_MODE -> {
                        val w = playerState.videoWidth.takeIf { it > 0 } ?: currentItem.width.takeIf { it > 0 } ?: 16
                        val h = playerState.videoHeight.takeIf { it > 0 } ?: currentItem.height.takeIf { it > 0 } ?: 9
                        pipHost?.requestEnterPip(w, h)
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.ARCHIVE_PAPERLESS -> onArchiveToPaperless?.invoke(currentItem)
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.FRAME_GRAB -> {
                        viewModel.pauseVideo(); onEditVideoFrameGrab?.invoke(currentItem.uri)
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.STABILIZE_SUBTITLES -> {
                        viewModel.pauseVideo(); onEditVideoPower?.invoke(currentItem.uri)
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.AB_LOOP_CONTROLS -> ui.showAbLoopDialog = true
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.MANUAL_DECODER -> ui.showDecoderDialog = true
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.MEDIA_REPAIR -> {
                        viewModel.pauseVideo(); onTryRepairUri?.invoke(currentItem.uri)
                    }
                    com.danielsapps.suite1337.ui.gallery.viewer.ViewerSheetActionId.OPEN_EXTERNAL_EDITOR -> launchExternalEditor?.invoke(currentItem)
                }
            }
        )
    }

    if (ui.showRenameDialog && currentItem != null) {
        com.danielsapps.suite1337.ui.explorer.ExplorerTextPromptDialog(
            title = stringResource(R.string.viewer_rename_dialog_title),
            label = stringResource(R.string.viewer_rename_dialog_label),
            initialValue = currentItem.displayName,
            confirmLabel = stringResource(R.string.viewer_action_rename),
            onConfirm = { newName ->
                ui.showRenameDialog = false
                viewModel.renameCurrentItem(currentItem, newName)
            },
            onDismiss = { ui.showRenameDialog = false }
        )
    }

    if (ui.showAbLoopDialog) {
        AlertDialog(
            onDismissRequest = { ui.showAbLoopDialog = false },
            title = { Text(stringResource(R.string.viewer_ab_dialog_title)) },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.abLoop.startMs != null,
                        onClick = viewModel::setAbLoopStart,
                        label = { Text(stringResource(R.string.viewer_ab_set_a)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = state.abLoop.endMs != null,
                        onClick = viewModel::setAbLoopEnd,
                        label = { Text(stringResource(R.string.viewer_ab_set_b)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    FilterChip(
                        selected = state.abLoop.isEnabled,
                        onClick = viewModel::toggleAbLoop,
                        label = { Text(stringResource(R.string.viewer_ab_loop)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    if (state.abLoop.startMs != null || state.abLoop.endMs != null) {
                        FilterChip(
                            selected = false,
                            onClick = viewModel::clearAbLoop,
                            label = { Text(stringResource(R.string.viewer_ab_clear)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { ui.showAbLoopDialog = false }) { Text(stringResource(R.string.common_dismiss)) }
            }
        )
    }

    if (ui.showDecoderDialog) {
        AlertDialog(
            onDismissRequest = { ui.showDecoderDialog = false },
            title = { Text(stringResource(R.string.viewer_decoder_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    com.danielsapps.suite1337.core.player.PlayerEnginePreference.entries.forEach { pref ->
                        TrackOptionRow(
                            label = stringResource(pref.labelRes),
                            selected = playerState.preference == pref,
                            onClick = {
                                viewModel.setEnginePreference(pref)
                                ui.showDecoderDialog = false
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { ui.showDecoderDialog = false }) { Text(stringResource(R.string.common_dismiss)) }
            }
        )
    }
}
