package com.danielsapps.suite1337.ui.power

import androidx.compose.ui.platform.LocalResources
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ExportProgressCard
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TracksAudioSyncScreen(
    viewModel: TracksAudioSyncViewModel,
    initialUri: Uri? = null,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.metadata == null) {
            viewModel.loadMedia(initialUri)
        }
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.loadMedia(uri)
    }

    val isRunning = state.progress is MediaProgress.Queued || state.progress is MediaProgress.Running

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.tracks_sync_title),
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TracksSyncTab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.setTab(tab) },
                        label = { Text(stringResource(tab.labelRes)) }
                    )
                }
            }

            Button(
                onClick = { picker.launch(arrayOf("video/*")) },
                enabled = !isRunning,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (state.metadata == null) stringResource(R.string.tracks_sync_pick_file)
                    else stringResource(R.string.tracks_sync_change_file, state.metadata?.fileName.orEmpty())
                )
            }

            state.errorMessage?.let { err ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            val meta = state.metadata
            if (meta != null) {
                if (state.activeTab == TracksSyncTab.STRIP_TRACKS) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.tracks_sync_select_heading),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (meta.hasVideo) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = state.keepVideo,
                                        onCheckedChange = viewModel::setKeepVideo
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.tracks_sync_video_track,
                                            meta.videoStream?.resolutionLabel.orEmpty(),
                                            meta.videoStream?.codecLabel.orEmpty()
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            val unknownLang = stringResource(R.string.tracks_sync_lang_und)
                            val audioTracks = meta.audioStreams
                            if (audioTracks.isNotEmpty()) {
                                audioTracks.forEachIndexed { idx, track ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = idx in state.selectedAudioIndices,
                                            onCheckedChange = { viewModel.toggleAudioTrack(idx) }
                                        )
                                        Text(
                                            text = stringResource(
                                                R.string.tracks_sync_audio_track_full,
                                                idx + 1,
                                                track.codecLabel,
                                                track.channelsUiText().asString(),
                                                track.language ?: unknownLang
                                            ),
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            } else if (meta.hasAudio) {
                                val audioFallback = stringResource(R.string.tracks_sync_audio_fallback)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = 0 in state.selectedAudioIndices,
                                        onCheckedChange = { viewModel.toggleAudioTrack(0) }
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.tracks_sync_audio_track_simple,
                                            meta.audioStream?.codecLabel ?: audioFallback
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            meta.subtitleTracks.forEachIndexed { idx, sub ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = idx in state.selectedSubtitleIndices,
                                        onCheckedChange = { viewModel.toggleSubtitleTrack(idx) }
                                    )
                                    Text(
                                        text = stringResource(
                                            R.string.tracks_sync_sub_track,
                                            idx + 1,
                                            sub.language ?: unknownLang,
                                            sub.mimeType
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.tracks_sync_offset_heading),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            val signedOffset = if (state.audioOffsetMs >= 0) "+${state.audioOffsetMs}" else "${state.audioOffsetMs}"
                            Text(
                                text = when {
                                    state.audioOffsetMs > 0 -> stringResource(R.string.tracks_sync_offset_delay, signedOffset)
                                    state.audioOffsetMs < 0 -> stringResource(R.string.tracks_sync_offset_advance, signedOffset)
                                    else -> stringResource(R.string.tracks_sync_offset_none, signedOffset)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                            SuiteSlider(
                                value = state.audioOffsetMs.toFloat(),
                                onValueChange = { viewModel.setAudioOffsetMs(((it / 25f).toInt() * 25L)) },
                                valueRange = -3_000f..3_000f
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(-500L, -250L, -100L, 0L, 100L, 250L, 500L).forEach { preset ->
                                    val signedChip = if (preset > 0) "+$preset" else "$preset"
                                    FilterChip(
                                        selected = state.audioOffsetMs == preset,
                                        onClick = { viewModel.setAudioOffsetMs(preset) },
                                        label = { Text(stringResource(R.string.tracks_sync_offset_chip, signedChip)) }
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = viewModel::exportNow,
                        enabled = !isRunning,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            stringResource(
                                if (state.activeTab == TracksSyncTab.STRIP_TRACKS) {
                                    R.string.tracks_sync_btn_strip
                                } else {
                                    R.string.tracks_sync_btn_sync
                                }
                            )
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.enqueueJob()
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    resources.getString(R.string.tracks_sync_queued_snack)
                                )
                            }
                        },
                        enabled = !isRunning,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            Icons.Default.Queue,
                            contentDescription = stringResource(R.string.tracks_sync_queue_cd)
                        )
                    }
                }
            }

            ExportProgressCard(
                progress = state.progress,
                onCancel = viewModel::cancelExport,
                onInspectOutput = onInspectOutput,
                onDismiss = viewModel::dismissProgress
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
