package com.danielsapps.suite1337.ui.ai.enhancer

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FaceRetouchingNatural
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import com.danielsapps.suite1337.ui.components.ResumeStudioDraftBanner
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.enhancer.AlphaUpscaleMode
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerContentProfile
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerExecutionBackend
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerQualityPreset
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerQualityTier
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerTileSizeOption
import com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier
import com.danielsapps.suite1337.core.ai.enhancer.TargetResamplePolicy
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.ui.components.AppTopBar
import kotlin.math.roundToInt

private val BACKDROP_SWATCHES: List<Pair<Int, Int>> = listOf(
    R.string.enhancer_swatch_white to 0xFFFFFFFF.toInt(),
    R.string.enhancer_swatch_black to 0xFF101216.toInt(),
    R.string.enhancer_swatch_gray to 0xFFD9DEE7.toInt(),
    R.string.enhancer_swatch_blue to 0xFF2B6CB0.toInt(),
    R.string.enhancer_swatch_green to 0xFF19A974.toInt(),
    R.string.enhancer_swatch_cream to 0xFFF6EFE4.toInt()
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AiEnhancerStudioScreen(
    viewModel: AiEnhancerStudioViewModel,
    initialUris: List<Uri> = emptyList(),
    onOpenModelManager: (() -> Unit)?,
    onOpenActivityHub: () -> Unit,
    onOpenOutputFolder: ((localPath: String?, externalTreeUri: Uri?) -> Unit)?,
    onInspectOutput: ((Uri) -> Unit)?,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showCustomModelSheet by remember { mutableStateOf(false) }
    var expandAllBatchResolutions by remember { mutableStateOf(false) }
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }

    LaunchedEffect(initialUris) {
        if (initialUris.isNotEmpty()) {
            viewModel.seedInitialUris(initialUris)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { msg ->
            snackbarHostState.showSnackbar(msg.asString(context))
        }
    }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            viewModel.addImages(uris)
        }
    }

    val outputFolderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            val friendly = runCatching {
                DocumentsContract.getTreeDocumentId(treeUri).substringAfter(':', treeUri.lastPathSegment.orEmpty())
            }.getOrNull()
            viewModel.setCustomOutputFolderTree(treeUri, friendly)
        }
    }

    val activeJobsCount = remember(state.enhancerBatchJobs) {
        state.enhancerBatchJobs.count { it.status.isActive }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.enhancer_studio_title),
                subtitle = state.activeItem?.let {
                    stringResource(
                        R.string.enhancer_header_sub_dims,
                        it.displayName,
                        it.sourceWidth,
                        it.sourceHeight
                    )
                } ?: stringResource(R.string.enhancer_studio_subtitle_idle),
                onBack = onBack,
                actions = {
                    IconButton(onClick = { showCustomModelSheet = true }) {
                        Icon(
                            Icons.Rounded.Memory,
                            contentDescription = stringResource(R.string.enhancer_models_cd)
                        )
                    }
                    IconButton(onClick = onOpenActivityHub) {
                        if (activeJobsCount > 0) {
                            BadgedBox(badge = { Badge { Text("$activeJobsCount") } }) {
                                Icon(
                                    Icons.Rounded.Queue,
                                    contentDescription = stringResource(R.string.enhancer_activity_cd)
                                )
                            }
                        } else {
                            Icon(
                                Icons.Rounded.Queue,
                                contentDescription = stringResource(R.string.enhancer_activity_cd)
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (state.pendingDraftSummary != null) {
                item(key = "resume_draft_banner") {
                    ResumeStudioDraftBanner(
                        draftSummary = state.pendingDraftSummary,
                        onResume = viewModel::resumeSavedDraft,
                        onDiscard = viewModel::discardSavedDraft,
                        isBusy = state.isRunningSingle
                    )
                }
            }

            item(key = "enhancer_presets_bar") {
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
                                text = stringResource(R.string.enhancer_presets_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            OutlinedButton(
                                onClick = {
                                    newPresetName = ""
                                    showSavePresetDialog = true
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.BookmarkAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.enhancer_save_preset_btn), maxLines = 2)
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            state.enhancerPresets.forEach { preset ->
                                FilterChip(
                                    selected = preset.config == state.config,
                                    onClick = { viewModel.applyEnhancerPreset(preset) },
                                    label = { Text(preset.name, maxLines = 2) },
                                    trailingIcon = if (!preset.isBuiltIn) {
                                        {
                                            IconButton(
                                                onClick = { viewModel.deleteCustomEnhancerPreset(preset.id) },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = stringResource(R.string.enhancer_delete_preset_cd),
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    } else {
                                        null
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // 1. Multi-Image Source Bar & Live Calculated Resolution Preview
            item(key = "source_strip") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = { multiPhotoPicker.launch(arrayOf("image/*")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.enhancer_add_photos_count, state.items.size))
                            }
                            if (state.items.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = viewModel::clearAllImages,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.enhancer_clear_count, state.items.size))
                                }
                            }
                            OutlinedButton(
                                onClick = { showCustomModelSheet = true },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.enhancer_models_count, state.allModels.count { it.isInstalled }))
                            }
                        }

                        if (state.items.isEmpty()) {
                            Text(
                                text = stringResource(R.string.enhancer_empty_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                itemsIndexed(state.items, key = { idx, item -> "${idx}_${item.uri}" }) { idx, item ->
                                    val selected = idx == state.selectedPreviewIndex
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) {
                                            MaterialTheme.colorScheme.primaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surface
                                        },
                                        border = BorderStroke(
                                            width = if (selected) 2.dp else 1.dp,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.outlineVariant
                                            }
                                        ),
                                        modifier = Modifier.clickable { viewModel.selectPreviewIndex(idx) }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Column {
                                                Text(
                                                    text = item.displayName,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.widthIn(min = 96.dp, max = 160.dp)
                                                )
                                                Text(
                                                    text = "${item.sourceWidth}×${item.sourceHeight} → ${item.resolutionPlan.outputWidth}×${item.resolutionPlan.outputHeight}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            IconButton(
                                                onClick = { viewModel.removeImage(idx) },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = stringResource(R.string.enhancer_remove_cd),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            state.activeItem?.let { active ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = active.resolutionPlan.previewSummary,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        if (active.resolutionPlan.usesStreamedPipeline) {
                                            Text(
                                                text = stringResource(R.string.enhancer_streamed_8k_hint),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }

                            if (state.items.size > 1) {
                                TextButton(
                                    onClick = { expandAllBatchResolutions = !expandAllBatchResolutions },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(
                                        if (expandAllBatchResolutions) {
                                            stringResource(R.string.enhancer_hide_batch_res)
                                        } else {
                                            stringResource(R.string.enhancer_show_all_res, state.items.size)
                                        }
                                    )
                                }
                                if (expandAllBatchResolutions) {
                                    val previewLimit = minOf(state.items.size, 50)
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        for (i in 0 until previewLimit) {
                                            val it = state.items[i]
                                            Text(
                                                text = "• ${it.displayName}: ${it.resolutionPlan.previewSummary}",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                        if (state.items.size > previewLimit) {
                                            Text(
                                                text = stringResource(
                                                    R.string.enhancer_more_items_queued,
                                                    state.items.size - previewLimit
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Missing Model Quick Gate (On-demand SHA-256 Downloader)
            state.missingRequiredModel?.let { missing ->
                item(key = "missing_model_gate") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                                Text(
                                    text = stringResource(
                                        R.string.enhancer_missing_model_title,
                                        stringResource(missing.capability.titleRes),
                                        missing.recommendedModelName
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Button(
                                    onClick = { viewModel.downloadCatalogModel(missing.recommendedModelId, forceMobile = false) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.enhancer_download_recommended))
                                }
                                OutlinedButton(
                                    onClick = { showCustomModelSheet = true },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.enhancer_browse_import_custom))
                                }
                            }
                        }
                    }
                }
            }

            // 3. Interactive Preview & Zoom-Synced A/B Split-Slider Canvas
            if (state.beforePreviewBitmap != null) {
                item(key = "preview_canvas") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val active = state.activeItem
                            val beforeBmp = state.beforePreviewBitmap!!
                            val afterBmp = state.afterPreviewBitmap
                            if (afterBmp != null && active != null) {
                                ZoomSyncedSplitComparisonCanvas(
                                    beforeBitmap = beforeBmp,
                                    afterBitmap = afterBmp,
                                    beforeLabel = stringResource(
                                        R.string.enhancer_before_label,
                                        active.sourceWidth,
                                        active.sourceHeight
                                    ),
                                    afterLabel = stringResource(
                                        R.string.enhancer_after_label,
                                        state.lastRunResult?.outputWidth ?: active.resolutionPlan.outputWidth,
                                        state.lastRunResult?.outputHeight ?: active.resolutionPlan.outputHeight
                                    )
                                )
                                state.lastRunResult?.let { res ->
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.enhancer_engine_elapsed,
                                                res.engineSummary,
                                                res.elapsedMs
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (onInspectOutput != null) {
                                            OutlinedButton(
                                                onClick = { onInspectOutput(res.exportedUri) },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(stringResource(R.string.enhancer_inspect_output))
                                            }
                                        }
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 180.dp, max = 300.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF1D2025)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        bitmap = beforeBmp.asImageBitmap(),
                                        contentDescription = stringResource(R.string.enhancer_source_preview_cd),
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            if (state.isRunningSingle) {
                                LinearProgressIndicator(
                                    progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${state.progressPercent}% • ${state.progressMessage}",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = viewModel::cancelInteractiveSingle) {
                                        Text(stringResource(R.string.common_cancel))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Scaling Mode & Target Minimum Resolution Card
            item(key = "scaling_card") {
                val cfg = state.config
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.enhancer_superres_heading),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.enhancer_superres_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(
                                checked = cfg.enableSuperRes,
                                onCheckedChange = viewModel::updateEnableSuperRes
                            )
                        }

                        if (cfg.enableSuperRes) {
                            HorizontalDivider()
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                EnhancerScalingMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = cfg.scalingMode == mode,
                                        onClick = { viewModel.updateScalingMode(mode) },
                                        label = { Text(stringResource(mode.labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }

                            if (cfg.scalingMode == EnhancerScalingMode.FIXED_MULTIPLIER) {
                                Text(
                                    stringResource(R.string.enhancer_fixed_mult_heading),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FixedScaleMultiplier.entries.forEach { mult ->
                                        FilterChip(
                                            selected = cfg.fixedMultiplier == mult,
                                            onClick = { viewModel.updateFixedMultiplier(mult) },
                                            label = { Text(mult.label) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    stringResource(R.string.enhancer_target_res_heading),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    TargetResolutionPreset.entries.forEach { preset ->
                                        FilterChip(
                                            selected = cfg.targetPreset == preset,
                                            onClick = { viewModel.updateTargetPreset(preset) },
                                            label = { Text(stringResource(preset.labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }

                                if (cfg.targetPreset == TargetResolutionPreset.CUSTOM) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = state.customMinWidthInput,
                                            onValueChange = { viewModel.updateCustomMinDimensions(it, state.customMinHeightInput) },
                                            label = { Text(stringResource(R.string.enhancer_min_width_label)) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                        OutlinedTextField(
                                            value = state.customMinHeightInput,
                                            onValueChange = { viewModel.updateCustomMinDimensions(state.customMinWidthInput, it) },
                                            label = { Text(stringResource(R.string.enhancer_min_height_label)) },
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            singleLine = true,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.enhancer_orientation_aware_title),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = stringResource(
                                                if (cfg.orientationAware) {
                                                    R.string.enhancer_orientation_aware_on
                                                } else {
                                                    R.string.enhancer_orientation_aware_off
                                                }
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    SuiteSwitch(
                                        checked = cfg.orientationAware,
                                        onCheckedChange = viewModel::updateOrientationAware
                                    )
                                }

                                Text(
                                    stringResource(R.string.enhancer_resample_heading),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    TargetResamplePolicy.entries.forEach { policy ->
                                        FilterChip(
                                            selected = cfg.resamplePolicy == policy,
                                            onClick = { viewModel.updateResamplePolicy(policy) },
                                            label = { Text(stringResource(policy.labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }
                            }

                            HorizontalDivider()
                            Text(
                                stringResource(R.string.enhancer_quality_tier_heading),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                EnhancerQualityTier.entries.forEach { tier ->
                                    FilterChip(
                                        selected = cfg.qualityTier == tier,
                                        onClick = { viewModel.updateQualityTier(tier) },
                                        label = {
                                            Text(
                                                stringResource(
                                                    R.string.enhancer_quality_tier_entry,
                                                    stringResource(tier.labelRes),
                                                    stringResource(tier.subtitleRes)
                                                )
                                            )
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }

                            Text(
                                stringResource(R.string.enhancer_content_profile_heading),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                EnhancerContentProfile.entries.forEach { profile ->
                                    FilterChip(
                                        selected = cfg.contentProfile == profile,
                                        onClick = { viewModel.updateContentProfile(profile) },
                                        label = { Text(stringResource(profile.labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. Portrait, 1-Tap B&W Colorization & Instant BG Removal
            item(key = "specialized_passes_card") {
                val cfg = state.config
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            stringResource(R.string.enhancer_extras_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        // Portrait Enhancer
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.FaceRetouchingNatural, contentDescription = null)
                                Column {
                                    Text(
                                        stringResource(R.string.enhancer_portrait_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.enhancer_portrait_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            SuiteSwitch(checked = cfg.enablePortraitEnhance, onCheckedChange = viewModel::updateEnablePortraitEnhance)
                        }
                        if (cfg.enablePortraitEnhance) {
                            Text(
                                stringResource(R.string.enhancer_portrait_blend, (cfg.portraitBlendStrength * 100f).roundToInt()),
                                style = MaterialTheme.typography.labelMedium
                            )
                            SuiteSlider(
                                value = cfg.portraitBlendStrength,
                                onValueChange = viewModel::updatePortraitBlendStrength,
                                valueRange = 0.2f..1.0f
                            )
                        }

                        HorizontalDivider()

                        // B&W Colorization
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.Palette, contentDescription = null)
                                Column {
                                    Text(
                                        stringResource(R.string.enhancer_colorize_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.enhancer_colorize_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            SuiteSwitch(checked = cfg.enableBwColorize, onCheckedChange = viewModel::updateEnableBwColorize)
                        }
                        if (cfg.enableBwColorize) {
                            Text(
                                stringResource(R.string.enhancer_colorize_vibrance, (cfg.colorizeSaturation * 100f).roundToInt()),
                                style = MaterialTheme.typography.labelMedium
                            )
                            SuiteSlider(
                                value = cfg.colorizeSaturation,
                                onValueChange = viewModel::updateColorizeSaturation,
                                valueRange = 0.5f..1.5f
                            )
                        }

                        HorizontalDivider()

                        // Background Removal
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Rounded.PersonRemove, contentDescription = null)
                                Column {
                                    Text(
                                        stringResource(R.string.enhancer_bg_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.enhancer_bg_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            SuiteSwitch(checked = cfg.enableBgRemoval, onCheckedChange = viewModel::updateEnableBgRemoval)
                        }
                        if (cfg.enableBgRemoval) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = !cfg.bgRemovalSolidBackdrop,
                                    onClick = { viewModel.updateBgRemovalBackdrop(false) },
                                    label = { Text(stringResource(R.string.enhancer_bg_transparent)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = cfg.bgRemovalSolidBackdrop,
                                    onClick = { viewModel.updateBgRemovalBackdrop(true) },
                                    label = { Text(stringResource(R.string.enhancer_bg_solid)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                            if (cfg.bgRemovalSolidBackdrop) {
                                BackdropSwatchRow(
                                    selectedArgb = cfg.bgRemovalBackdropArgb,
                                    onSelectArgb = { argb -> viewModel.updateBgRemovalBackdrop(true, argb) }
                                )
                            }
                            Text(
                                stringResource(R.string.enhancer_bg_feather, cfg.bgRemovalFeatherPx),
                                style = MaterialTheme.typography.labelMedium
                            )
                            SuiteSlider(
                                value = cfg.bgRemovalFeatherPx.toFloat(),
                                onValueChange = { viewModel.updateBgRemovalFeatherAndExpand(it.roundToInt(), cfg.bgRemovalExpandPx) },
                                valueRange = 0f..10f
                            )
                        }
                    }
                }
            }

            // 6. Hardware Backend, Tiling & Transparent Image Handling
            item(key = "hardware_tiling_alpha_card") {
                val cfg = state.config
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            stringResource(R.string.enhancer_hw_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val showRemoteGpu = state.ioPaintConfigured &&
                                state.settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO)
                            EnhancerExecutionBackend.entries.forEach { backend ->
                                if (backend == EnhancerExecutionBackend.REMOTE_2TIER_GPU && !showRemoteGpu) {
                                    return@forEach
                                }
                                FilterChip(
                                    selected = cfg.executionBackend == backend,
                                    onClick = { viewModel.updateExecutionBackend(backend) },
                                    label = { Text(stringResource(backend.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        if (cfg.executionBackend == EnhancerExecutionBackend.ON_DEVICE_ONNX) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.enhancer_hw_accel_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.enhancer_hw_accel_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                SuiteSwitch(checked = cfg.preferHardwareAcceleration, onCheckedChange = viewModel::updatePreferHardwareAcceleration)
                            }

                            Text(
                                stringResource(R.string.enhancer_tile_heading),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                EnhancerTileSizeOption.entries.forEach { opt ->
                                    FilterChip(
                                        selected = cfg.tileSizeOption == opt,
                                        onClick = { viewModel.updateTileSizeOption(opt) },
                                        label = {
                                            Text(opt.labelRes?.let { stringResource(it) } ?: opt.label)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                        }

                        HorizontalDivider()
                        Text(
                            stringResource(R.string.enhancer_alpha_heading),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AlphaUpscaleMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = cfg.alphaMode == mode,
                                    onClick = { viewModel.updateAlphaMode(mode) },
                                    label = { Text(stringResource(mode.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        if (cfg.alphaMode == AlphaUpscaleMode.SOLID_FILL) {
                            BackdropSwatchRow(
                                selectedArgb = cfg.solidFillArgb,
                                onSelectArgb = viewModel::updateSolidFillArgb
                            )
                        }
                    }
                }
            }

            // 7. Output Format, Quality Presets, Folder & Extended EXIF
            item(key = "export_exif_card") {
                val cfg = state.config
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            stringResource(R.string.enhancer_output_heading),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )

                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            EnhancerOutputFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = cfg.outputFormat == fmt,
                                    onClick = { viewModel.updateOutputFormat(fmt) },
                                    label = { Text(fmt.label) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }

                        if (cfg.outputFormat.supportsQuality) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                EnhancerQualityPreset.entries.forEach { preset ->
                                    FilterChip(
                                        selected = cfg.qualityPreset == preset,
                                        onClick = { viewModel.updateQualityPreset(preset) },
                                        label = { Text(preset.label) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.enhancer_quality_pct, cfg.effectiveEncodingQuality),
                                style = MaterialTheme.typography.labelMedium
                            )
                            SuiteSlider(
                                value = cfg.effectiveEncodingQuality.toFloat(),
                                onValueChange = { viewModel.updateCustomQuality(it.roundToInt()) },
                                valueRange = 10f..100f
                            )
                        }

                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                stringResource(R.string.enhancer_output_folder_row, state.outputFolderLabel.asString()),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(
                                    onClick = { outputFolderPicker.launch(null) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text(stringResource(R.string.enhancer_choose_custom_folder))
                                }
                                if (!state.settings.customExportTreeUri.isNullOrBlank()) {
                                    OutlinedButton(
                                        onClick = { viewModel.setCustomOutputFolderTree(null, null) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.enhancer_reset_default_folder))
                                    }
                                }
                                if (onOpenOutputFolder != null) {
                                    Button(
                                        onClick = {
                                            val (path, extUri) = viewModel.resolveOutputFolderNavigationTarget()
                                            onOpenOutputFolder(path, extUri)
                                        },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.enhancer_open_output_folder))
                                    }
                                }
                            }
                        }

                        HorizontalDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.enhancer_exif_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    stringResource(R.string.enhancer_exif_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(
                                checked = cfg.preserveExifMetadata,
                                onCheckedChange = { enabled -> viewModel.updatePreserveExif(enabled, cfg.preserveGpsTags) }
                            )
                        }

                        if (cfg.preserveExifMetadata) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.enhancer_gps_title),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.enhancer_gps_sub),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                SuiteSwitch(
                                    checked = cfg.preserveGpsTags,
                                    onCheckedChange = { gps -> viewModel.updatePreserveExif(true, gps) }
                                )
                            }
                        }
                    }
                }
            }

            // 8. Run & Unlimited Batch Queue Controls
            item(key = "execute_and_queue_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = viewModel::runInteractiveSingle,
                                enabled = state.items.isNotEmpty() && !state.isRunningSingle,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.enhancer_btn_preview))
                            }
                            OutlinedButton(
                                onClick = viewModel::enqueueUnlimitedBatch,
                                enabled = state.items.isNotEmpty(),
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Rounded.Queue, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.enhancer_btn_queue_batch, state.items.size))
                            }
                        }

                        if (state.enhancerBatchJobs.isNotEmpty()) {
                            HorizontalDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.enhancer_batch_queue_heading),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 8.dp)
                                )
                                TextButton(onClick = onOpenActivityHub) {
                                    Text(stringResource(R.string.enhancer_btn_open_hub))
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (state.enhancerBatchJobs.any { !it.status.isActive }) {
                                    OutlinedButton(
                                        onClick = viewModel::clearCompletedBatchJobs,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.enhancer_btn_clear_completed))
                                    }
                                }
                                if (state.enhancerBatchJobs.any { it.status == BatchJobStatus.QUEUED }) {
                                    OutlinedButton(
                                        onClick = viewModel::clearQueuedBatchJobs,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.enhancer_btn_clear_queued))
                                    }
                                }
                            }
                            state.enhancerBatchJobs.take(6).forEach { job ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = job.title,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string.enhancer_job_status_pct,
                                                    job.status.label,
                                                    job.progressPercent
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        job.statusDetail?.let { detail ->
                                            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (job.status.isActive) {
                                            LinearProgressIndicator(
                                                progress = { (job.progressPercent / 100f).coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (job.status == BatchJobStatus.RUNNING || job.status == BatchJobStatus.QUEUED) {
                                                OutlinedButton(
                                                    onClick = { viewModel.pauseBatchJob(job.id) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(stringResource(R.string.enhancer_btn_pause))
                                                }
                                                OutlinedButton(
                                                    onClick = { viewModel.cancelBatchJob(job.id) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(stringResource(R.string.common_cancel))
                                                }
                                            } else if (job.status == BatchJobStatus.PAUSED) {
                                                Button(
                                                    onClick = { viewModel.resumeBatchJob(job.id) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(stringResource(R.string.enhancer_btn_resume))
                                                }
                                                OutlinedButton(
                                                    onClick = { viewModel.cancelBatchJob(job.id) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Text(stringResource(R.string.common_cancel))
                                                }
                                            } else if (job.status == BatchJobStatus.FAILED || job.status == BatchJobStatus.PARTIAL_SUCCESS) {
                                                OutlinedButton(
                                                    onClick = { viewModel.retryBatchJob(job.id) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) {
                                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text(stringResource(R.string.enhancer_btn_retry_failed))
                                                }
                                            }
                                            if (!job.status.isActive) {
                                                TextButton(onClick = { viewModel.removeBatchJob(job.id) }) {
                                                    Text(stringResource(R.string.common_dismiss))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCustomModelSheet) {
        AiEnhancerCustomModelSheet(
            allModels = state.allModels,
            downloadStatuses = state.downloadStatuses,
            settings = state.settings,
            config = state.config,
            lastDiagnosticsMessage = state.customModelDiagnostics,
            isImporting = state.isImportingModel,
            onDismiss = { showCustomModelSheet = false },
            onDownloadModel = viewModel::downloadCatalogModel,
            onCancelDownload = viewModel::cancelCatalogDownload,
            onImportCustomFile = viewModel::importCustomModelFile,
            onRenameCustomModel = viewModel::renameCustomModel,
            onDeleteCustomModel = viewModel::deleteCustomModel,
            onSelectOverrideModel = viewModel::selectModelOverride,
            onOpenFullModelManager = onOpenModelManager?.let { openMgr ->
                {
                    showCustomModelSheet = false
                    openMgr()
                }
            }
        )
    }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            title = { Text(stringResource(R.string.enhancer_save_preset_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.enhancer_save_preset_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = newPresetName,
                        onValueChange = { newPresetName = it },
                        label = { Text(stringResource(R.string.enhancer_save_preset_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveCurrentAsEnhancerPreset(newPresetName)
                        showSavePresetDialog = false
                    },
                    enabled = newPresetName.isNotBlank()
                ) {
                    Text(stringResource(R.string.enhancer_sheet_save_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackdropSwatchRow(
    selectedArgb: Int,
    onSelectArgb: (Int) -> Unit
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        BACKDROP_SWATCHES.forEach { (labelRes, argb) ->
            val selected = selectedArgb == argb
            FilterChip(
                selected = selected,
                onClick = { onSelectArgb(argb) },
                leadingIcon = {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                    )
                },
                label = { Text(stringResource(labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}
