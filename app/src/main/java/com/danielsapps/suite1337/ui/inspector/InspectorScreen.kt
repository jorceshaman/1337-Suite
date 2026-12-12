package com.danielsapps.suite1337.ui.inspector

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ExportProgressCard
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.collections.first
import kotlin.collections.ifEmpty
import kotlin.collections.mapIndexed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectorScreen(
    viewModel: InspectorViewModel,
    initialUri: Uri?,
    onPlayMedia: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.inspectUri(uri)
        }
    }

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.metadata?.uri != initialUri) {
            viewModel.inspectUri(initialUri)
        }
    }

    val isStripping = state.stripProgress is MediaProgress.Queued ||
        state.stripProgress is MediaProgress.Running

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.inspector_screen_title),
                onBack = onBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { picker.launch(arrayOf("video/*", "audio/*", "image/*", "*/*")) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.inspector_pick_btn))
                }

                state.metadata?.let { meta ->
                    OutlinedButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText(
                                    resources.getString(R.string.inspector_clip_label),
                                    meta.toTechnicalReport()
                                )
                            )
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    resources.getString(R.string.inspector_copied_snack)
                                )
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.inspector_copy_cd)
                        )
                    }
                }
            }

            if (state.isLoading) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalArrangement = Arrangement.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            state.errorMessage?.let { msg ->
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg.asString(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            val meta = state.metadata
            if (meta == null && !state.isLoading) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = stringResource(R.string.inspector_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.inspector_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (meta != null) {
                // Quick contextual action bar (Strip Privacy Metadata for photos, Universal Player for video/audio)
                if (meta.isImage) {
                    Button(
                        onClick = viewModel::stripPrivacyMetadata,
                        enabled = !isStripping,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.PrivacyTip, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.inspector_strip_privacy_btn))
                    }
                } else if (onPlayMedia != null) {
                    OutlinedButton(
                        onClick = { onPlayMedia(meta.uri) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(stringResource(R.string.inspector_play_btn))
                    }
                }

                ExportProgressCard(
                    progress = state.stripProgress,
                    onCancel = viewModel::cancelStrip,
                    onInspectOutput = { cleanedUri -> viewModel.inspectUri(cleanedUri) },
                    onDismiss = viewModel::dismissStripProgress
                )

                val fileSizeText = meta.formattedFileSizeUiText().asString()
                val unknownLabel = stringResource(R.string.inspector_val_unknown)
                InspectorSectionCard(
                    title = stringResource(R.string.inspector_sec_container),
                    icon = Icons.Default.Info,
                    rows = buildList {
                        add(stringResource(R.string.inspector_row_file_name) to meta.fileName)
                        add(stringResource(R.string.inspector_row_file_size) to fileSizeText)
                        add(stringResource(R.string.inspector_row_mime) to (meta.containerMimeType ?: unknownLabel))
                        add(
                            stringResource(R.string.inspector_row_ext) to stringResource(
                                R.string.inspector_val_dot_ext,
                                meta.containerExtension
                            )
                        )
                        if (!meta.isImage) {
                            add(
                                stringResource(R.string.inspector_row_duration) to stringResource(
                                    R.string.inspector_val_duration_ms,
                                    meta.formattedDuration,
                                    meta.durationMs
                                )
                            )
                            meta.overallBitrateBps?.let {
                                add(
                                    stringResource(R.string.inspector_row_overall_bitrate) to MediaMetadataInfo.formatBitrate(it)
                                )
                            }
                        }
                    }
                )

                val noneLabel = stringResource(R.string.inspector_val_none)
                meta.imageStream?.let { img ->
                    InspectorSectionCard(
                        title = stringResource(R.string.inspector_sec_image),
                        icon = Icons.Default.Image,
                        rows = buildList {
                            add(stringResource(R.string.inspector_row_format) to img.formatLabel)
                            add(
                                stringResource(R.string.inspector_row_resolution) to stringResource(
                                    R.string.inspector_val_img_res,
                                    img.resolutionLabel,
                                    img.megapixelsLabel
                                )
                            )
                            img.colorSpaceName?.let {
                                add(stringResource(R.string.inspector_row_color_space) to it)
                            }
                            add(
                                stringResource(R.string.inspector_row_gainmap) to stringResource(
                                    if (img.hasUltraHdrGainmap) R.string.inspector_val_gainmap_present
                                    else R.string.inspector_val_none
                                )
                            )
                            if (img.isAnimated) {
                                add(
                                    stringResource(R.string.inspector_row_animation) to stringResource(
                                        R.string.inspector_val_animated
                                    )
                                )
                            }
                        }
                    )

                    img.exif?.let { ex ->
                        InspectorSectionCard(
                            title = stringResource(R.string.inspector_sec_exif),
                            icon = Icons.Default.PrivacyTip,
                            rows = buildList {
                                add(
                                    stringResource(R.string.inspector_row_privacy_status) to stringResource(
                                        if (ex.hasSensitiveMetadata) R.string.inspector_val_privacy_sensitive
                                        else R.string.inspector_val_privacy_clean
                                    )
                                )
                                ex.cameraSummary?.let {
                                    add(stringResource(R.string.inspector_row_camera) to it)
                                }
                                ex.lensModel?.takeIf { it.isNotBlank() }?.let {
                                    add(stringResource(R.string.inspector_row_lens) to it)
                                }
                                ex.exposureSummary?.let {
                                    add(stringResource(R.string.inspector_row_exposure) to it)
                                }
                                ex.dateTimeOriginal?.takeIf { it.isNotBlank() }?.let {
                                    add(stringResource(R.string.inspector_row_date_taken) to it)
                                }
                                ex.software?.takeIf { it.isNotBlank() }?.let {
                                    add(stringResource(R.string.inspector_row_software) to it)
                                }
                                if (ex.hasGps) {
                                    add(
                                        stringResource(R.string.inspector_row_gps) to stringResource(
                                            R.string.inspector_val_gps_coords,
                                            ex.gpsLatitude ?: 0.0,
                                            ex.gpsLongitude ?: 0.0
                                        )
                                    )
                                } else {
                                    add(stringResource(R.string.inspector_row_gps) to noneLabel)
                                }
                            }
                        )
                    }
                }

                meta.videoStream?.let { v ->
                    InspectorSectionCard(
                        title = stringResource(R.string.inspector_sec_video),
                        icon = Icons.Default.Movie,
                        rows = buildList {
                            add(
                                stringResource(R.string.inspector_row_codec) to stringResource(
                                    R.string.inspector_val_codec_pair,
                                    v.codecLabel,
                                    v.codecMime
                                )
                            )
                            add(stringResource(R.string.inspector_row_display_res) to v.resolutionLabel)
                            add(
                                stringResource(R.string.inspector_row_encoded_frame) to stringResource(
                                    R.string.inspector_val_encoded_frame,
                                    v.width,
                                    v.height,
                                    v.rotationDegrees
                                )
                            )
                            v.frameRate?.let {
                                add(
                                    stringResource(R.string.inspector_row_frame_rate) to stringResource(
                                        R.string.inspector_val_fps,
                                        it
                                    )
                                )
                            }
                            v.bitrateBps?.let {
                                add(
                                    stringResource(R.string.inspector_row_stream_bitrate) to MediaMetadataInfo.formatBitrate(it)
                                )
                            }
                            v.profile?.let {
                                add(stringResource(R.string.inspector_row_profile_id) to it.toString())
                            }
                            add(
                                stringResource(R.string.inspector_row_dynamic_range) to stringResource(
                                    if (v.isHdr) R.string.inspector_val_hdr10
                                    else R.string.inspector_val_sdr
                                )
                            )
                        }
                    )
                }

                val unknownLang = stringResource(R.string.tracks_sync_lang_und)
                val allAudio = meta.audioStreams.ifEmpty { listOfNotNull(meta.audioStream) }
                if (allAudio.size == 1) {
                    val a = allAudio.first()
                    val channelsText = a.channelsUiText().asString()
                    InspectorSectionCard(
                        title = stringResource(R.string.inspector_sec_audio_single),
                        icon = Icons.Default.AudioFile,
                        rows = buildList {
                            add(
                                stringResource(R.string.inspector_row_codec) to stringResource(
                                    R.string.inspector_val_codec_pair,
                                    a.codecLabel,
                                    a.codecMime
                                )
                            )
                            add(
                                stringResource(R.string.inspector_row_sample_rate) to stringResource(
                                    R.string.inspector_val_hz,
                                    a.sampleRateHz
                                )
                            )
                            add(stringResource(R.string.inspector_row_channels) to channelsText)
                            a.language?.takeIf { it.isNotBlank() }?.let {
                                add(stringResource(R.string.inspector_row_language) to it)
                            }
                            a.bitrateBps?.let {
                                add(
                                    stringResource(R.string.inspector_row_stream_bitrate) to MediaMetadataInfo.formatBitrate(it)
                                )
                            }
                        }
                    )
                } else if (allAudio.size > 1) {
                    val multiRows = allAudio.mapIndexed { idx, a ->
                        val lang = a.language?.takeIf { it.isNotBlank() } ?: unknownLang
                        val br = a.bitrateBps?.let { " • ${MediaMetadataInfo.formatBitrate(it)}" }.orEmpty()
                        val chText = a.channelsUiText().asString()
                        stringResource(R.string.inspector_audio_track_label, idx + 1, lang) to
                            stringResource(
                                R.string.inspector_audio_track_val,
                                a.codecLabel,
                                a.sampleRateHz,
                                chText,
                                br
                            )
                    }
                    InspectorSectionCard(
                        title = stringResource(R.string.inspector_sec_audio_multi, allAudio.size),
                        icon = Icons.Default.AudioFile,
                        rows = multiRows
                    )
                }

                if (meta.subtitleTracks.isNotEmpty()) {
                    InspectorSectionCard(
                        title = stringResource(R.string.inspector_sec_subtitles, meta.subtitleTracks.size),
                        icon = Icons.Default.Subtitles,
                        rows = meta.subtitleTracks.map { s ->
                            stringResource(R.string.inspector_sub_track_label, s.trackIndex + 1) to
                                stringResource(
                                    R.string.inspector_sub_track_val,
                                    s.mimeType,
                                    s.language ?: unknownLang
                                )
                        }
                    )
                }

                val nonEmptyTags = buildList {
                    if (meta.tags.title.isNotBlank()) add(stringResource(R.string.inspector_row_tag_title) to meta.tags.title)
                    if (meta.tags.artist.isNotBlank()) add(stringResource(R.string.inspector_row_tag_artist) to meta.tags.artist)
                    if (meta.tags.album.isNotBlank()) add(stringResource(R.string.inspector_row_tag_album) to meta.tags.album)
                    if (meta.tags.year.isNotBlank()) add(stringResource(R.string.inspector_row_tag_year) to meta.tags.year)
                    if (meta.tags.genre.isNotBlank()) add(stringResource(R.string.inspector_row_tag_genre) to meta.tags.genre)
                    if (meta.tags.trackNumber.isNotBlank()) add(stringResource(R.string.inspector_row_tag_track) to meta.tags.trackNumber)
                }
                if (nonEmptyTags.isNotEmpty()) {
                    InspectorSectionCard(
                        title = stringResource(R.string.inspector_sec_tags),
                        icon = Icons.Default.Info,
                        rows = nonEmptyTags
                    )
                }
            }
        }
    }
}

@Composable
private fun InspectorSectionCard(
    title: String,
    icon: ImageVector,
    rows: List<Pair<String, String>>
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            rows.forEachIndexed { index, (label, value) ->
                if (index > 0) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 7.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.42f)
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(0.58f)
                    )
                }
            }
        }
    }
}
