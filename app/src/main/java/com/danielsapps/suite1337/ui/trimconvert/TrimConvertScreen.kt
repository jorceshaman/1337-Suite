package com.danielsapps.suite1337.ui.trimconvert

import androidx.compose.ui.platform.LocalResources
import com.danielsapps.suite1337.ui.components.StatusChip
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Queue
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.StudioCompatibilityInput
import com.danielsapps.suite1337.core.media.StudioOptionCompatibility
import com.danielsapps.suite1337.core.media.StudioOriginalLabels
import com.danielsapps.suite1337.core.media.StudioOriginalResolver
import com.danielsapps.suite1337.core.media.StudioSubtitleAction
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.share.ShareMediaKind
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ExportProgressCard
import com.danielsapps.suite1337.ui.components.MaxLengthAndWindowTrimCard
import com.danielsapps.suite1337.ui.components.PlatformPresetChipRow
import com.danielsapps.suite1337.ui.components.TargetFileSizeCard
import com.danielsapps.suite1337.ui.components.VideoPreviewPlayer
import com.danielsapps.suite1337.ui.settings.labelRes
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TrimConvertScreen(
    viewModel: TrimConvertViewModel,
    ffmpegAvailable: Boolean,
    hasBatchQueueSupport: Boolean = false,
    initialUri: Uri? = null,
    initialBatchUris: List<Uri> = emptyList(),
    onOpenPresetsSheet: (() -> Unit)? = null,
    onTryRepairUri: ((Uri) -> Unit)? = null,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(initialUri, initialBatchUris) {
        if (state.metadata == null) {
            val primary = initialUri ?: initialBatchUris.firstOrNull()
            if (primary != null) {
                viewModel.loadMedia(primary, initialBatchUris.drop(1))
            }
        }
    }

    val openMediaLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadMedia(uri)
        }
    }

    val openMultipleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.loadMedia(uris.first(), uris.drop(1))
        }
    }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { targetUri ->
        if (targetUri != null) {
            viewModel.startExport(explicitTargetUri = targetUri)
        }
    }

    val isExportRunning = state.progress is MediaProgress.Queued || state.progress is MediaProgress.Running

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(state.mode.titleRes),
                onBack = onBack,
                actions = {
                    if (onOpenPresetsSheet != null) {
                        IconButton(onClick = onOpenPresetsSheet) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = stringResource(R.string.trim_convert_presets_cd)
                            )
                        }
                    }
                }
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
            if (state.metadata == null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.trim_convert_picker_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.trim_convert_picker_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Pick Input Buttons (single or multi-video batch)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { openMediaLauncher.launch(MediaFormatRegistry.STUDIO_PICKER_MIME_TYPES) },
                    enabled = !isExportRunning,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        if (state.metadata == null) stringResource(R.string.trim_convert_select_file)
                        else stringResource(R.string.trim_convert_change_file, state.metadata?.fileName.orEmpty())
                    )
                }
                if (hasBatchQueueSupport) {
                    OutlinedButton(
                        onClick = { openMultipleLauncher.launch(MediaFormatRegistry.STUDIO_PICKER_MIME_TYPES) },
                        enabled = !isExportRunning,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.trim_convert_batch_btn))
                    }
                }
            }

            if (state.additionalBatchUris.isNotEmpty()) {
                val batchTotal = state.additionalBatchUris.size + 1
                StatusChip(
                    label = {
                        Text(pluralStringResource(R.plurals.trim_convert_batch_mode_banner, batchTotal, batchTotal))
                    }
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
                // Mode Selector (file-first: shown only after a file is loaded and probed)
                StudioDropdown(
                    label = stringResource(R.string.trim_convert_mode_label),
                    options = EditorToolMode.entries.map { modeOption ->
                        StudioOption(
                            value = modeOption,
                            label = stringResource(modeOption.titleRes)
                        )
                    },
                    selected = state.mode,
                    onSelect = viewModel::setMode
                )

                val compatBase = remember(state.containerFormat, state.videoCodec, state.audioCodec, state.mode, meta) {
                    StudioCompatibilityInput(
                        container = state.containerFormat,
                        videoCodec = state.videoCodec,
                        audioCodec = state.audioCodec,
                        extractAudioOnly = state.mode == EditorToolMode.EXTRACT_AUDIO || !meta.hasVideo,
                        hasCoverImageToVideo = false,
                        hdrToSdrToneMap = false,
                        subtitleAction = StudioSubtitleAction.COPY_SOFT,
                        hasExternalSubtitle = false
                    )
                }

                // Source summary + Instant copy indicator
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = meta.fileName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        val fileSizeStr = meta.formattedFileSizeUiText().asString()
                        val detail = buildString {
                            append(fileSizeStr)
                            meta.videoStream?.let { append(" • ${it.resolutionLabel} ${it.codecLabel}") }
                            meta.audioStream?.let { append(" • ${it.codecLabel}") }
                        }
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    StatusChip(
                        modifier = Modifier.weight(1f, fill = false),
                        leadingIcon = { Icon(Icons.Default.Bolt, contentDescription = null) },
                        label = {
                            Text(
                                stringResource(
                                    if (state.willRemuxLosslessly) R.string.trim_convert_badge_instant
                                    else R.string.trim_convert_badge_reencode
                                )
                            )
                        },
                        containerColor = if (state.willRemuxLosslessly) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    )
                }

                // Shared Platform Presets strip
                if (state.mode != EditorToolMode.SPLIT) {
                    PlatformPresetChipRow(
                        selectedPreset = state.selectedPlatformPreset,
                        mediaKind = if (state.mode == EditorToolMode.EXTRACT_AUDIO) ShareMediaKind.AUDIO else ShareMediaKind.VIDEO,
                        useSafeWhatsAppLimit = state.useSafeWhatsAppLimit,
                        onSelectPreset = viewModel::applyPlatformPreset,
                        onToggleSafeWhatsAppLimit = viewModel::toggleSafeWhatsAppLimit
                    )
                }

                // ExoPlayer Interactive Preview
                VideoPreviewPlayer(
                    uri = meta.uri,
                    startMs = if (state.mode == EditorToolMode.SPLIT) 0L else state.startMs,
                    endMs = if (state.mode == EditorToolMode.SPLIT) meta.durationMs else state.endMs,
                    seekRequestMs = state.seekRequestMs,
                    onPositionChanged = viewModel::onPlayheadChanged
                )

                if (state.mode != EditorToolMode.SPLIT) {
                    MaxLengthAndWindowTrimCard(
                        totalDurationMs = meta.durationMs,
                        startMs = state.startMs,
                        endMs = state.endMs,
                        playheadMs = state.playheadMs,
                        maxLengthMs = state.maxLengthMs,
                        customMaxLengthInput = state.customMaxLengthInput,
                        speedFactor = state.speedFactor,
                        showSpeedUpToFit = meta.hasVideo && state.mode != EditorToolMode.EXTRACT_AUDIO,
                        onSelectMaxLengthMs = viewModel::setMaxLengthMs,
                        onCustomMaxLengthChange = viewModel::onCustomMaxLengthChange,
                        onUpdateTrimRange = viewModel::updateTrimRange,
                        onSlideWindow = viewModel::slideTrimWindow,
                        onPinStartA = viewModel::pinStartToPlayheadA,
                        onPinEndB = viewModel::pinEndToPlayheadB,
                        onNudgeStart = viewModel::nudgeStart,
                        onNudgeEnd = viewModel::nudgeEnd,
                        onApplySpeedFactor = viewModel::setSpeedFactor
                    )
                } else {
                    // Split Controls Card
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.trim_convert_split_config),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            StudioDropdown(
                                label = stringResource(R.string.trim_convert_split_config),
                                options = SplitStrategy.entries.map { strat ->
                                    StudioOption(value = strat, label = stringResource(strat.labelRes))
                                },
                                selected = state.splitStrategy,
                                onSelect = viewModel::setSplitStrategy
                            )

                            if (state.splitStrategy == SplitStrategy.AT_PLAYHEAD && meta.durationMs > 200L) {
                                Text(
                                    text = stringResource(
                                        R.string.trim_convert_split_point,
                                        MediaMetadataInfo.formatDurationMs(state.splitMarkerMs)
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    SuiteSlider(
                                        value = state.splitMarkerMs.toFloat(),
                                        onValueChange = { viewModel.updateSplitMarker(it.toLong()) },
                                        valueRange = 100f..(meta.durationMs - 100L).coerceAtLeast(200L).toFloat()
                                    )
                                }
                                OutlinedButton(
                                    onClick = viewModel::setSplitMarkerToPlayhead,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.ContentCut, contentDescription = null)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(stringResource(R.string.trim_convert_split_at_playhead))
                                }
                            } else if (state.splitStrategy == SplitStrategy.EQUAL_PARTS) {
                                StudioDropdown(
                                    label = stringResource(R.string.trim_convert_equal_parts_count, state.equalSplitParts),
                                    options = listOf(2, 3, 4, 5, 6, 8, 10).map { count ->
                                        StudioOption(
                                            value = count,
                                            label = pluralStringResource(R.plurals.trim_convert_parts_chip, count, count)
                                        )
                                    },
                                    selected = state.equalSplitParts,
                                    onSelect = viewModel::setEqualSplitParts
                                )
                            }

                            val segs = state.computeSplitSegments()
                            segs.forEachIndexed { idx, seg ->
                                Text(
                                    text = stringResource(
                                        R.string.trim_convert_part_range,
                                        idx + 1,
                                        MediaMetadataInfo.formatDurationMs(seg.startMs),
                                        MediaMetadataInfo.formatDurationMs(seg.endMs)
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // Target File Size Auto-Tuning Card (available in Convert, Trim, and Extract Audio!)
                if (state.mode != EditorToolMode.SPLIT) {
                    val vPlan = state.videoTargetPlan
                    val aPlan = state.audioTargetPlan
                    TargetFileSizeCard(
                        useTargetSizeMode = state.useTargetSizeMode,
                        onToggleTargetSizeMode = viewModel::setUseTargetSizeMode,
                        targetSizeInput = state.targetSizeMbInput,
                        onTargetSizeInputChange = viewModel::setTargetSizeMbInput,
                        unitIsKb = state.targetSizeUnitKb,
                        onUnitIsKbChange = viewModel::setTargetSizeUnitKb,
                        quickPresetsMb = listOf(8.0, 10.0, 16.0, 20.0, 25.0, 50.0, 100.0),
                        quickPresetsKb = listOf(500, 1024, 2048, 5120),
                        showVideoOptions = meta.hasVideo && state.mode != EditorToolMode.EXTRACT_AUDIO,
                        lockResolution = state.lockResolution,
                        onLockResolutionChange = viewModel::setLockResolution,
                        strictSizeCap = state.strictSizeCap,
                        onStrictSizeCapChange = viewModel::setStrictSizeCap,
                        planSummaryLine = vPlan?.summaryLine ?: aPlan?.summaryLine,
                        planAlreadyFits = vPlan?.alreadyFits ?: aPlan?.alreadyFits ?: false,
                        planWarning = vPlan?.warningMessage ?: aPlan?.warningMessage
                    )
                }

                // Convert / Compress / Audio Codec Options
                if (state.mode == EditorToolMode.CONVERT) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.trim_convert_codec_card_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )

                            if (meta.hasVideo) {
                                val videoOptions = VideoCodecOption.entries.map { option ->
                                    val flag = StudioOptionCompatibility.videoCodec(compatBase, meta, option)
                                    StudioOption(
                                        value = option,
                                        label = if (option == VideoCodecOption.MATCH_SOURCE) {
                                            StudioOriginalLabels.videoCodec(meta).asString()
                                        } else {
                                            stringResource(option.labelRes)
                                        },
                                        enabled = flag.compatible,
                                        note = flag.reason?.asString()
                                    )
                                }
                                StudioDropdown(
                                    label = stringResource(R.string.trim_convert_video_codec),
                                    options = videoOptions,
                                    selected = state.videoCodec,
                                    onSelect = viewModel::setVideoCodec
                                )

                                val resolutions = listOf(
                                    null to StudioOriginalLabels.resolution(meta).asString(),
                                    2160 to stringResource(R.string.trim_convert_res_4k),
                                    1080 to stringResource(R.string.trim_convert_res_1080),
                                    720 to stringResource(R.string.trim_convert_res_720),
                                    480 to stringResource(R.string.trim_convert_res_480)
                                )
                                StudioDropdown(
                                    label = stringResource(R.string.trim_convert_res_cap),
                                    options = resolutions.map { (heightPx, label) ->
                                        StudioOption(value = heightPx, label = label)
                                    },
                                    selected = state.targetHeightPx,
                                    onSelect = viewModel::setTargetResolution
                                )
                            }

                            val availableAudioOptions = buildList {
                                add(AudioCodecOption.MATCH_SOURCE)
                                add(AudioCodecOption.AAC)
                                if (ffmpegAvailable) {
                                    add(AudioCodecOption.OPUS)
                                    add(AudioCodecOption.MP3)
                                }
                                add(AudioCodecOption.MUTE)
                            }
                            StudioDropdown(
                                label = stringResource(R.string.trim_convert_audio_track),
                                options = availableAudioOptions.map { option ->
                                    val flag = StudioOptionCompatibility.audioCodec(compatBase, meta, option)
                                    StudioOption(
                                        value = option,
                                        label = if (option == AudioCodecOption.MATCH_SOURCE) {
                                            StudioOriginalLabels.audioCodec(meta).asString()
                                        } else {
                                            stringResource(option.labelRes)
                                        },
                                        enabled = flag.compatible,
                                        note = flag.reason?.asString()
                                    )
                                },
                                selected = state.audioCodec,
                                onSelect = viewModel::setAudioCodec
                            )

                            if (ffmpegAvailable) {
                                val sourceContainer = StudioOriginalResolver.containerFromExtension(meta.containerExtension)
                                val containers = buildList {
                                    if (sourceContainer != null) add(sourceContainer)
                                    listOf(
                                        ContainerFormat.MP4,
                                        ContainerFormat.MKV,
                                        ContainerFormat.MOV,
                                        ContainerFormat.WEBM
                                    ).forEach { if (it !in this) add(it) }
                                }
                                StudioDropdown(
                                    label = stringResource(R.string.trim_convert_container_format),
                                    options = containers.map { container ->
                                        val flag = StudioOptionCompatibility.container(compatBase, meta, container)
                                        StudioOption(
                                            value = container,
                                            label = if (container == sourceContainer) {
                                                StudioOriginalLabels.container(meta).asString()
                                            } else {
                                                stringResource(container.labelRes)
                                            },
                                            enabled = flag.compatible,
                                            note = flag.reason?.asString()
                                        )
                                    },
                                    selected = state.containerFormat,
                                    onSelect = viewModel::setContainerFormat
                                )
                            }
                        }
                    }
                } else if (state.mode == EditorToolMode.EXTRACT_AUDIO) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.trim_convert_audio_output_format),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            val extractCodecs = buildList {
                                add(AudioCodecOption.MATCH_SOURCE)
                                add(AudioCodecOption.AAC)
                                if (ffmpegAvailable) {
                                    add(AudioCodecOption.MP3)
                                    add(AudioCodecOption.OPUS)
                                }
                            }
                            StudioDropdown(
                                label = stringResource(R.string.trim_convert_audio_output_format),
                                options = extractCodecs.map { option ->
                                    StudioOption(
                                        value = option,
                                        label = if (option == AudioCodecOption.MATCH_SOURCE) {
                                            StudioOriginalLabels.audioCodec(meta).asString()
                                        } else {
                                            stringResource(option.labelRes)
                                        }
                                    )
                                },
                                selected = state.audioCodec,
                                onSelect = viewModel::setAudioCodec
                            )
                        }
                    }
                } else if (state.mode == EditorToolMode.TRIM && meta.hasAudio) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = state.audioCodec == AudioCodecOption.MUTE,
                            onClick = {
                                viewModel.setAudioCodec(
                                    if (state.audioCodec == AudioCodecOption.MUTE) AudioCodecOption.MATCH_SOURCE
                                    else AudioCodecOption.MUTE
                                )
                            },
                            label = { Text(stringResource(R.string.trim_convert_mute_audio)) }
                        )
                    }
                }

                // Export Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val batchCount = state.additionalBatchUris.size + 1
                    Button(
                        onClick = {
                            if (state.additionalBatchUris.isNotEmpty()) {
                                viewModel.startExport(null)
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        resources.getQuantityString(
                                            R.plurals.trim_convert_queued_batch_snack,
                                            batchCount,
                                            batchCount
                                        )
                                    )
                                }
                            } else {
                                viewModel.startExport(explicitTargetUri = null)
                            }
                        },
                        enabled = !isExportRunning,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Text(
                            if (state.additionalBatchUris.isNotEmpty()) {
                                pluralStringResource(
                                    R.plurals.trim_convert_queue_batch_btn,
                                    batchCount,
                                    batchCount
                                )
                            } else when (state.mode) {
                                EditorToolMode.TRIM -> stringResource(R.string.trim_convert_btn_trim)
                                EditorToolMode.SPLIT -> {
                                    val splitCount = state.computeSplitSegments().size
                                    pluralStringResource(R.plurals.trim_convert_split_btn, splitCount, splitCount)
                                }
                                EditorToolMode.CONVERT -> stringResource(R.string.trim_convert_btn_convert)
                                EditorToolMode.EXTRACT_AUDIO -> stringResource(R.string.trim_convert_btn_extract)
                            }
                        )
                    }

                    if (state.mode != EditorToolMode.SPLIT && state.additionalBatchUris.isEmpty()) {
                        OutlinedButton(
                            onClick = {
                                val ext = when {
                                    state.mode == EditorToolMode.EXTRACT_AUDIO && state.audioCodec == AudioCodecOption.MP3 -> "mp3"
                                    state.mode == EditorToolMode.EXTRACT_AUDIO && state.audioCodec == AudioCodecOption.OPUS -> "ogg"
                                    state.mode == EditorToolMode.EXTRACT_AUDIO -> "m4a"
                                    else -> state.containerFormat.extension
                                }
                                saveAsLauncher.launch("${meta.fileName.substringBeforeLast('.')}_out.$ext")
                            },
                            enabled = !isExportRunning,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                Icons.Default.SaveAs,
                                contentDescription = stringResource(R.string.trim_convert_save_as_cd)
                            )
                        }
                    }

                    if (hasBatchQueueSupport) {
                        OutlinedButton(
                            onClick = {
                                viewModel.enqueueToBatchQueue()
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        resources.getString(R.string.trim_convert_queued_snack)
                                    )
                                }
                            },
                            enabled = !isExportRunning,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                Icons.Default.Queue,
                                contentDescription = stringResource(R.string.trim_convert_queue_cd)
                            )
                        }
                    }
                }
            }

            // Progress / Result Card
            ExportProgressCard(
                progress = state.progress,
                onCancel = viewModel::cancelExport,
                onInspectOutput = onInspectOutput,
                onTryRepair = state.metadata?.uri?.let { uri ->
                    onTryRepairUri?.let { cb -> { cb(uri) } }
                },
                onDismiss = viewModel::dismissProgress
            )

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
