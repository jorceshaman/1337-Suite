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
    onEditPhotoStripExif: (Uri) -> Unit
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
}
