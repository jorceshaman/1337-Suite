package com.danielsapps.suite1337.ui.merge

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import com.danielsapps.suite1337.ui.components.SuiteRangeSlider
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason
import com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import com.danielsapps.suite1337.core.studio.merge.MultiClipMergeCommandBuilder
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ExportProgressCard
import com.danielsapps.suite1337.ui.components.StatusChip
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.studio.EstimatedSizeSummaryCard
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MergeScreen(
    viewModel: MergeViewModel,
    hasBatchQueueSupport: Boolean = false,
    initialUris: List<Uri> = emptyList(),
    onInspectOutput: ((Uri) -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    queueBadgeSlot: (@Composable () -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty() && state.clips.isEmpty()) {
            viewModel.addClips(initialUris)
        }
    }

    val isRunning = state.progress is MediaProgress.Queued || state.progress is MediaProgress.Running

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.studio_drawer_multi_clip_merger_title),
                onBack = onBack,
                actions = {
                    if (state.clips.isNotEmpty() && !isRunning) {
                        IconButton(onClick = viewModel::clearClips) {
                            Icon(
                                Icons.Default.DeleteSweep,
                                contentDescription = stringResource(R.string.merge_clear_all_cd)
                            )
                        }
                    }
                    queueBadgeSlot?.invoke()
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MultiClipMergerPanel(
                viewModel = viewModel,
                hasBatchQueueSupport = hasBatchQueueSupport,
                onInspectOutput = onInspectOutput,
                onQueuedFeedback = {
                    scope.launch {
                        snackbarHostState.showSnackbar(resources.getString(R.string.merge_queued_snack))
                    }
                    onOpenQueue?.invoke()
                }
            )
        }
    }
}

/**
 * Reusable Multi-Clip Video & Audio Merger panel embedded in both [MergeScreen] and
 * [MediaStudioScreen] (`StudioPanel.MERGE`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultiClipMergerPanel(
    viewModel: MergeViewModel,
    hasBatchQueueSupport: Boolean = true,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onQueuedFeedback: (() -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val multiPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addClips(uris)
        }
    }
    val isRunning = state.progress is MediaProgress.Queued || state.progress is MediaProgress.Running
    val density = LocalDensity.current
    val reorderThresholdPx = remember(density) { with(density) { 88.dp.toPx() } }

    var draggedClipId by remember { mutableStateOf<String?>(null) }
    var dragAccumulatedPx by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(
            onClick = { multiPicker.launch(arrayOf("video/*", "audio/*")) },
            enabled = !isRunning,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                stringResource(
                    if (state.clips.isEmpty()) R.string.merge_pick_empty else R.string.merge_pick_more
                )
            )
        }

        if (state.isInspecting) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator()
            }
        }

        state.errorMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = msg.asString(),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }

        if (state.clips.isEmpty() && !state.isInspecting) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Text(
                        text = stringResource(R.string.merge_intro_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.merge_intro_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        if (state.clips.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.merge_clips_summary,
                        state.clips.size,
                        state.clips.size,
                        MediaMetadataInfo.formatDurationMs(state.totalDurationMs)
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 8.dp)
                )
                if (state.clips.size >= 2) {
                    StatusChip(
                        leadingIcon = { Icon(Icons.Default.Bolt, contentDescription = null) },
                        label = {
                            Text(
                                stringResource(
                                    if (state.canLosslesslyTransmux) R.string.merge_badge_instant
                                    else R.string.merge_badge_normalize
                                )
                            )
                        }
                    )
                }
            }

            // Clip cards with drag-to-reorder handles, per-clip trim RangeSlider, and gain slider
            state.clips.forEachIndexed { index, clip ->
                val isDragged = draggedClipId == clip.id
                MergeClipCard(
                    index = index,
                    totalClips = state.clips.size,
                    clip = clip,
                    isRunning = isRunning,
                    modifier = Modifier
                        .zIndex(if (isDragged) 4f else 0f)
                        .graphicsLayer {
                            translationY = if (isDragged) dragAccumulatedPx else 0f
                            scaleX = if (isDragged) 1.02f else 1f
                            scaleY = if (isDragged) 1.02f else 1f
                        },
                    dragHandleModifier = Modifier.pointerInput(clip.id, state.clips.size, isRunning) {
                        if (isRunning || state.clips.size < 2) return@pointerInput
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggedClipId = clip.id
                                dragAccumulatedPx = 0f
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragAccumulatedPx += dragAmount.y
                                val currentIdx = viewModel.uiState.value.clips.indexOfFirst { it.id == clip.id }
                                if (currentIdx >= 0) {
                                    if (dragAccumulatedPx > reorderThresholdPx && currentIdx < viewModel.uiState.value.clips.lastIndex) {
                                        viewModel.moveClip(currentIdx, currentIdx + 1)
                                        dragAccumulatedPx -= reorderThresholdPx
                                    } else if (dragAccumulatedPx < -reorderThresholdPx && currentIdx > 0) {
                                        viewModel.moveClip(currentIdx, currentIdx - 1)
                                        dragAccumulatedPx += reorderThresholdPx
                                    }
                                }
                            },
                            onDragEnd = {
                                draggedClipId = null
                                dragAccumulatedPx = 0f
                            },
                            onDragCancel = {
                                draggedClipId = null
                                dragAccumulatedPx = 0f
                            }
                        )
                    },
                    onMoveUp = { viewModel.moveClipUp(index) },
                    onMoveDown = { viewModel.moveClipDown(index) },
                    onRemove = { viewModel.removeClip(index) },
                    onTrimChange = { s, e -> viewModel.updateClipTrim(clip.id, s, e) },
                    onResetTrim = { viewModel.resetClipTrim(clip.id) },
                    onGainChange = { db -> viewModel.updateClipGainDb(clip.id, db) }
                )
            }

            if (state.clips.size >= 2) {
                // Live Lossless Concat vs Normalized Join Banner
                LosslessStatusCard(
                    state = state,
                    onResetForLossless = viewModel::resetOptionsForLosslessCopy
                )

                // Transition & Normalization Options
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                text = stringResource(R.string.merge_transition_heading),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        StudioDropdown(
                            label = stringResource(R.string.merge_transition_label),
                            options = MergeTransitionType.entries.map {
                                StudioOption(it, stringResource(it.labelRes))
                            },
                            selected = state.transitionType,
                            onSelect = viewModel::setTransitionType
                        )

                        if (state.transitionType.usesXfade) {
                            val secText = String.format(Locale.US, "%.1f", state.transitionDurationSec)
                            Text(
                                text = stringResource(R.string.merge_transition_duration_label, secText),
                                style = MaterialTheme.typography.labelMedium
                            )
                            SuiteSlider(
                                value = state.transitionDurationSec,
                                onValueChange = viewModel::setTransitionDurationSec,
                                valueRange = 0.3f..3.0f
                            )
                        }

                        if (state.hasAnyVideo) {
                            StudioDropdown(
                                label = stringResource(R.string.merge_aspect_norm_label),
                                options = MergeAspectNormalization.entries.map {
                                    StudioOption(it, stringResource(it.labelRes))
                                },
                                selected = state.aspectNormalization,
                                onSelect = viewModel::setAspectNormalization
                            )

                            val resOptions = listOf<Int?>(null, 480, 720, 1080, 1440, 2160).map { h ->
                                StudioOption(
                                    h,
                                    if (h == null) stringResource(R.string.merge_res_original)
                                    else stringResource(R.string.merge_res_value, h)
                                )
                            }
                            StudioDropdown(
                                label = stringResource(R.string.merge_res_label),
                                options = resOptions,
                                selected = state.targetHeightPx,
                                onSelect = viewModel::setTargetResolution
                            )

                            val fpsOptions = listOf<Int?>(null, 24, 30, 50, 60).map { f ->
                                StudioOption(
                                    f,
                                    if (f == null) stringResource(R.string.merge_fps_original)
                                    else stringResource(R.string.merge_fps_value, f)
                                )
                            }
                            StudioDropdown(
                                label = stringResource(R.string.merge_fps_label),
                                options = fpsOptions,
                                selected = state.targetFps,
                                onSelect = viewModel::setTargetFps
                            )

                            HorizontalDivider()
                            Text(
                                text = stringResource(R.string.merge_output_encoding),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    VideoCodecOption.MATCH_SOURCE,
                                    VideoCodecOption.H264,
                                    VideoCodecOption.HEVC,
                                    VideoCodecOption.VP9,
                                    VideoCodecOption.AV1
                                ).forEach { option ->
                                    FilterChip(
                                        selected = state.videoCodec == option,
                                        onClick = { viewModel.setVideoCodec(option) },
                                        label = { Text(stringResource(option.labelRes)) }
                                    )
                                }
                            }
                        }

                        if (state.clips.any { it.metadata.hasAudio }) {
                            HorizontalDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text(
                                        text = stringResource(R.string.merge_loudnorm_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = stringResource(R.string.merge_loudnorm_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                SuiteSwitch(
                                    checked = state.normalizeLoudness,
                                    onCheckedChange = viewModel::setNormalizeLoudness
                                )
                            }

                            StudioDropdown(
                                label = stringResource(R.string.trim_convert_audio_output_format),
                                options = listOf(
                                    AudioCodecOption.MATCH_SOURCE,
                                    AudioCodecOption.AAC,
                                    AudioCodecOption.OPUS,
                                    AudioCodecOption.FLAC,
                                    AudioCodecOption.MP3,
                                    AudioCodecOption.MUTE
                                ).map { StudioOption(it, stringResource(it.labelRes)) },
                                selected = state.audioCodec,
                                onSelect = viewModel::setAudioCodec
                            )
                        }
                    }
                }

                // Live MediaSizeEstimator Preview Card
                EstimatedSizeSummaryCard(
                    estimate = state.sizeEstimate,
                    useTargetSizeMode = false,
                    targetSizeMbInput = "",
                    strictSizeCap = false,
                    lockResolution = false,
                    showVideoTargetOptions = false,
                    onToggleTargetSizeMode = {},
                    onTargetSizeMbChange = {},
                    onSelectQuickTargetMb = {},
                    onToggleStrictCap = {},
                    onToggleLockResolution = {}
                )

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { viewModel.startMerge() },
                        enabled = !isRunning,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(
                            pluralStringResource(
                                R.plurals.merge_action_btn,
                                state.clips.size,
                                state.clips.size
                            )
                        )
                    }

                    if (hasBatchQueueSupport) {
                        OutlinedButton(
                            onClick = {
                                viewModel.enqueueToBatchQueue()
                                onQueuedFeedback?.invoke()
                            },
                            enabled = !isRunning,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Queue, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(stringResource(R.string.merge_queue_activity_btn))
                        }
                    }
                }
            }
        }

        ExportProgressCard(
            progress = state.progress,
            onCancel = viewModel::cancelMerge,
            onInspectOutput = onInspectOutput,
            onDismiss = viewModel::dismissProgress
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MergeClipCard(
    index: Int,
    totalClips: Int,
    clip: MergeClipItem,
    isRunning: Boolean,
    modifier: Modifier = Modifier,
    dragHandleModifier: Modifier = Modifier,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    onTrimChange: (Long, Long) -> Unit,
    onResetTrim: () -> Unit,
    onGainChange: (Float) -> Unit
) {
    val durMs = clip.metadata.durationMs.coerceAtLeast(100L)
    val (effStart, effEnd) = clip.toSpec().effectiveRangeMs(durMs)
    val isTrimmed = clip.toSpec().isTrimmed(durMs)

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = stringResource(R.string.merge_drag_handle_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = dragHandleModifier
                        .size(32.dp)
                        .padding(end = 6.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            R.string.merge_clip_row_title,
                            index + 1,
                            clip.metadata.fileName
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val details = buildList {
                        add(clip.metadata.formattedDuration)
                        clip.metadata.videoStream?.let { v ->
                            add(v.resolutionLabel)
                            add(v.codecLabel)
                            v.pixelFormat?.let { add(it) }
                        }
                        clip.metadata.audioStream?.let { a ->
                            add("${a.codecLabel} ${a.sampleRateHz}Hz")
                        }
                    }.joinToString(" • ")
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                IconButton(onClick = onMoveUp, enabled = index > 0 && !isRunning) {
                    Icon(
                        Icons.Default.ArrowUpward,
                        contentDescription = stringResource(R.string.merge_move_up_cd)
                    )
                }
                IconButton(onClick = onMoveDown, enabled = index < totalClips - 1 && !isRunning) {
                    Icon(
                        Icons.Default.ArrowDownward,
                        contentDescription = stringResource(R.string.merge_move_down_cd)
                    )
                }
                IconButton(onClick = onRemove, enabled = !isRunning) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = stringResource(R.string.merge_remove_cd)
                    )
                }
            }

            // Per-clip Trim handles
            if (durMs > 200L) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(
                            R.string.merge_clip_trim_range,
                            MediaMetadataInfo.formatDurationMs(effStart),
                            MediaMetadataInfo.formatDurationMs(effEnd),
                            MediaMetadataInfo.formatDurationMs((effEnd - effStart).coerceAtLeast(100L))
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (isTrimmed) {
                        TextButton(onClick = onResetTrim, enabled = !isRunning) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(stringResource(R.string.merge_clip_reset_trim))
                        }
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    SuiteRangeSlider(
                        value = effStart.toFloat()..effEnd.toFloat(),
                        onValueChange = { range -> onTrimChange(range.start.toLong(), range.endInclusive.toLong()) },
                        valueRange = 0f..durMs.toFloat(),
                        enabled = !isRunning
                    )
                }
            }

            // Per-clip Audio Gain Trim (-12..+12 dB)
            if (clip.metadata.hasAudio) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(
                            R.string.merge_clip_gain_label,
                            MultiClipMergeCommandBuilder.formatSignedDb(clip.gainDb)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (abs(clip.gainDb) >= 0.05f) {
                        TextButton(onClick = { onGainChange(0f) }, enabled = !isRunning) {
                            Text(stringResource(R.string.merge_clip_reset_gain))
                        }
                    }
                }
                SuiteSlider(
                    value = clip.gainDb,
                    onValueChange = onGainChange,
                    valueRange = -12f..12f,
                    enabled = !isRunning
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LosslessStatusCard(
    state: MergeUiState,
    onResetForLossless: () -> Unit
) {
    val report = state.concatReport
    val containerColor = if (report.canLosslessConcat) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (report.canLosslessConcat) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = stringResource(
                    if (report.canLosslessConcat) R.string.merge_lossless_ready_title
                    else R.string.merge_normalize_needed_title
                ),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = contentColor
            )
            if (report.canLosslessConcat) {
                Text(
                    text = stringResource(R.string.merge_lossless_ready_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor
                )
            } else {
                val reasons = report.reasons.filter { it != LosslessConcatMismatchReason.TOO_FEW_CLIPS }
                reasons.forEach { reason ->
                    Text(
                        text = "• ${stringResource(reason.labelRes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor
                    )
                }
                val canResetToLossless = reasons.any {
                    it == LosslessConcatMismatchReason.TRANSITION_REQUIRES_ENCODE ||
                        it == LosslessConcatMismatchReason.AUDIO_FILTER_OR_GAIN_ACTIVE ||
                        it == LosslessConcatMismatchReason.CODEC_OR_SCALE_OVERRIDE
                }
                if (canResetToLossless) {
                    OutlinedButton(
                        onClick = onResetForLossless,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.merge_reset_for_lossless))
                    }
                }
            }
        }
    }
}
