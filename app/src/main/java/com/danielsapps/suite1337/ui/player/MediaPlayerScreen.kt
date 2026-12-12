package com.danielsapps.suite1337.ui.player

import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalPipHostController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.ui.components.AppTopBar
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaPlayerScreen(
    viewModel: MediaPlayerViewModel,
    initialUri: Uri?,
    settings: AppSettings = AppSettings(),
    onInspectUri: ((Uri) -> Unit)? = null,
    onTryRepairUri: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.playerState.collectAsStateWithLifecycle()
    val metaState by viewModel.metaState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val pipHost = LocalPipHostController.current
    val isInPip by (pipHost?.isInPipMode?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) })

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPositionMs by remember { mutableFloatStateOf(0f) }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.openUri(uri)
        }
    }

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.uri != initialUri) {
            viewModel.openUri(initialUri)
        }
    }

    LaunchedEffect(state.isPlaying, state.uri) {
        pipHost?.updatePlaybackState(isPlaying = state.uri != null && state.isPlaying)
    }

    DisposableEffect(lifecycleOwner, isInPip) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !isInPip) {
                viewModel.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            pipHost?.updatePlaybackState(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    if (isInPip && state.uri != null) {
        HybridPlayerSurface(
            player = viewModel.player,
            showEngineBadge = false,
            modifier = Modifier.fillMaxSize()
        )
        return
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.player_screen_title),
                onBack = onBack,
                actions = {
                    state.uri?.let { currentUri ->
                        if (settings.isFeatureVisible(AppFeature.PIP_PLAYBACK) && pipHost != null) {
                            IconButton(onClick = { pipHost.requestEnterPip() }) {
                                Icon(
                                    Icons.Default.PictureInPictureAlt,
                                    contentDescription = stringResource(R.string.viewer_pip_desc)
                                )
                            }
                        }
                        if (settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) && settings.backgroundAudioEnabled) {
                            IconButton(
                                onClick = {
                                    viewModel.pause()
                                    BackgroundAudioPlaybackService.startBackgroundPlayback(
                                        context = context,
                                        uri = currentUri,
                                        title = metaState.displayName
                                            ?: resources.getString(R.string.player_bg_default_title),
                                        positionMs = state.positionMs
                                    )
                                }
                            ) {
                                Icon(
                                    Icons.Default.Headphones,
                                    contentDescription = stringResource(R.string.player_action_play_in_bg_desc)
                                )
                            }
                        }
                        if (onInspectUri != null) {
                            IconButton(onClick = { onInspectUri(currentUri) }) {
                                Icon(
                                    Icons.Default.Info,
                                    contentDescription = stringResource(R.string.player_action_inspect_file_desc)
                                )
                            }
                        }
                        val conversionLauncher = com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher.current
                        val mediaRef = remember(currentUri, metaState.displayName) {
                            com.danielsapps.suite1337.core.conversion.ConversionSourceRef(
                                mountId = null,
                                path = if (currentUri.scheme == "file") currentUri.path else null,
                                uriString = currentUri.toString(),
                                displayName = metaState.displayName ?: currentUri.lastPathSegment ?: "media.mp4"
                            )
                        }
                        if (conversionLauncher != null &&
                            com.danielsapps.suite1337.core.conversion.FormatConversionRegistry.canConvert(listOf(mediaRef), settings)
                        ) {
                            var showOverflow by remember { mutableStateOf(false) }
                            androidx.compose.foundation.layout.Box {
                                IconButton(onClick = { showOverflow = true }) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = stringResource(R.string.viewer_cd_more_options)
                                    )
                                }
                                DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Default.Transform, contentDescription = null) },
                                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                        onClick = {
                                            showOverflow = false
                                            viewModel.pause()
                                            conversionLauncher(listOf(mediaRef))
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Button(
                onClick = { picker.launch(MediaFormatRegistry.STUDIO_PICKER_MIME_TYPES) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                Text(
                    if (metaState.displayName == null) {
                        stringResource(R.string.player_open_any_file)
                    } else {
                        stringResource(R.string.player_now_playing_file, metaState.displayName.orEmpty())
                    }
                )
            }

            // Engine Selector Row: Auto / ExoPlayer / VLC
            if (settings.isFeatureVisible(AppFeature.MANUAL_DECODER_OVERRIDE)) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.player_engine_card_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Text(
                                text = stringResource(
                                    R.string.player_engine_active_label,
                                    stringResource(state.activeEngine.labelRes)
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PlayerEnginePreference.entries.forEach { pref ->
                                FilterChip(
                                    selected = state.preference == pref,
                                    onClick = { viewModel.setEnginePreference(pref) },
                                    label = { Text(stringResource(pref.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        state.fallbackReason?.let { reason ->
                            Text(
                                text = reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (state.uri == null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = stringResource(R.string.player_intro_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.player_intro_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                val configuration = LocalConfiguration.current
                val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                val maxPlayerHeight = (configuration.screenHeightDp * if (isLandscape) 0.52f else 0.42f).dp
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxPlayerHeight),
                    contentAlignment = Alignment.Center
                ) {
                    HybridPlayerSurface(
                        player = viewModel.player,
                        showEngineBadge = true,
                        modifier = Modifier
                            .aspectRatio(16f / 9f, matchHeightConstraintsFirst = isLandscape)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                    )
                }

                state.errorMessage?.let { err ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = err,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (state.preference != PlayerEnginePreference.LIB_VLC) {
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.setEnginePreference(PlayerEnginePreference.LIB_VLC)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.player_retry_libvlc))
                                    }
                                }
                                val currentUri = state.uri
                                if (currentUri != null && onTryRepairUri != null && settings.isFeatureVisible(
                                        AppFeature.MEDIA_REPAIR)) {
                                    OutlinedButton(
                                        onClick = { onTryRepairUri(currentUri) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.Build, contentDescription = null)
                                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                                        Text(stringResource(R.string.viewer_try_repair))
                                    }
                                }
                            }
                        }
                    }
                }

                // Seekbar + Transport Controls
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val duration = state.durationMs.coerceAtLeast(1L)
                        val displayPos = if (isScrubbing) scrubPositionMs.toLong() else state.positionMs

                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            SuiteSlider(
                                value = displayPos.toFloat().coerceIn(0f, duration.toFloat()),
                                onValueChange = {
                                    isScrubbing = true
                                    scrubPositionMs = it
                                },
                                onValueChangeFinished = {
                                    isScrubbing = false
                                    viewModel.seekTo(scrubPositionMs.toLong())
                                },
                                valueRange = 0f..duration.toFloat(),
                                modifier = Modifier.fillMaxWidth()
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = MediaMetadataInfo.formatDurationMs(displayPos),
                                    style = MaterialTheme.typography.labelMedium
                                )
                                Text(
                                    text = MediaMetadataInfo.formatDurationMs(state.durationMs),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalIconButton(onClick = { viewModel.jumpBy(-10_000L) }) {
                                Icon(
                                    Icons.Default.Replay10,
                                    contentDescription = stringResource(R.string.player_skip_back_10s_desc)
                                )
                            }
                            Spacer(modifier = Modifier.padding(horizontal = 8.dp))
                            FilledIconButton(onClick = viewModel::togglePlayPause) {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = stringResource(
                                        if (state.isPlaying) R.string.player_action_pause else R.string.player_action_play
                                    )
                                )
                            }
                            Spacer(modifier = Modifier.padding(horizontal = 8.dp))
                            FilledTonalIconButton(onClick = { viewModel.jumpBy(10_000L) }) {
                                Icon(
                                    Icons.Default.Forward10,
                                    contentDescription = stringResource(R.string.player_skip_forward_10s_desc)
                                )
                            }
                        }
                    }
                }

                // Playback Speed
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.player_speed_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                                FilterChip(
                                    selected = abs(state.playbackSpeed - speed) < 0.01f,
                                    onClick = { viewModel.setPlaybackSpeed(speed) },
                                    label = { Text(stringResource(R.string.player_speed_chip, speed)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                }

                // Audio Tracks
                if (state.audioTracks.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.player_audio_tracks_count,
                                    state.audioTracks.size,
                                    state.audioTracks.size
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                state.audioTracks.forEach { track ->
                                    FilterChip(
                                        selected = track.isSelected,
                                        onClick = { viewModel.selectAudioTrack(track) },
                                        label = { Text(track.label) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Subtitle Tracks
                if (state.subtitleTracks.isNotEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.player_subtitle_tracks_count,
                                    state.subtitleTracks.size,
                                    state.subtitleTracks.size
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val noneSelected = state.subtitleTracks.none { it.isSelected }
                                FilterChip(
                                    selected = noneSelected,
                                    onClick = { viewModel.selectSubtitleTrack(null) },
                                    label = { Text(stringResource(R.string.player_subtitles_off)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                state.subtitleTracks.forEach { track ->
                                    FilterChip(
                                        selected = track.isSelected,
                                        onClick = { viewModel.selectSubtitleTrack(track) },
                                        label = { Text(track.label) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
