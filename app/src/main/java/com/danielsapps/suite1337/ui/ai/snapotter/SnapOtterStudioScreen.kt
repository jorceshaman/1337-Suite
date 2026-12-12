package com.danielsapps.suite1337.ui.ai.snapotter

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.ui.components.StatusChip
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.LayersClear
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterJobPhase
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterParamSpec
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterParamType
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineCategory
import com.danielsapps.suite1337.core.ai.snapotter.SnapOtterPipelineSpec
import com.danielsapps.suite1337.ui.ai.components.UnifiedMaskingCanvas
import com.danielsapps.suite1337.ui.ai.enhancer.ZoomSyncedSplitComparisonCanvas
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ResumeStudioDraftBanner
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SnapOtterStudioScreen(
    viewModel: SnapOtterStudioViewModel,
    onBack: () -> Unit,
    onOpenServerSettings: () -> Unit,
    onOpenModelManager: (() -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            viewModel.loadSourceImage(uri)
        }
    }

    val tierLabel = if (!state.hasSavedCredentials) {
        stringResource(R.string.snapotter_not_configured)
    } else {
        state.endpointSnapshot.state.label
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.snapotter_studio_title),
                subtitle = stringResource(R.string.snapotter_header_sub, tierLabel, state.pipelines.size),
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ResumeStudioDraftBanner(
                draftSummary = state.pendingDraftSummary,
                onResume = viewModel::resumeSavedDraft,
                onDiscard = viewModel::discardSavedDraft,
                isBusy = state.isProcessing || state.isExporting,
            )

            SnapOtterConnectionCard(
                state = state,
                tierLabel = tierLabel,
                onRetry = { viewModel.refreshDiscovery(forceRefresh = true) },
                onOpenServerSettings = onOpenServerSettings,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        imagePicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = 48.dp),
                    enabled = !state.isProcessing,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (state.sourceBitmap == null) {
                                R.string.snapotter_btn_select_photo
                            } else {
                                R.string.snapotter_btn_change_photo
                            }
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (state.resultBitmap != null) {
                    OutlinedButton(
                        onClick = { viewModel.toggleZoomCompare(!state.useZoomSyncedCompare) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Compare,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(
                                if (state.useZoomSyncedCompare) {
                                    R.string.snapotter_btn_mask_view
                                } else {
                                    R.string.snapotter_btn_zoom_compare
                                }
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val srcBmp = state.sourceBitmap
            if (srcBmp != null) {
                val resBmp = state.resultBitmap
                if (resBmp != null && state.useZoomSyncedCompare) {
                    ZoomSyncedSplitComparisonCanvas(
                        beforeBitmap = srcBmp,
                        afterBitmap = resBmp,
                        beforeLabel = stringResource(R.string.snapotter_before_label, srcBmp.width, srcBmp.height),
                        afterLabel = stringResource(R.string.snapotter_after_label, resBmp.width, resBmp.height),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    val pipeline = state.selectedPipeline
                    UnifiedMaskingCanvas(
                        sourceBitmap = srcBmp,
                        resultBitmap = resBmp,
                        maskHistory = state.maskHistory,
                        activeTool = state.activeTool,
                        onSelectTool = viewModel::selectMaskTool,
                        brushRadiusNormalized = state.brushRadiusNormalized,
                        onBrushRadiusChange = viewModel::setBrushRadius,
                        featherPx = state.featherPx,
                        onFeatherPxChange = viewModel::setFeatherPx,
                        dilationPx = state.dilationPx,
                        onDilationPxChange = viewModel::setDilationPx,
                        onCommitMaskOperation = viewModel::commitMaskOperation,
                        onUndo = viewModel::undoMask,
                        onRedo = viewModel::redoMask,
                        onInvertMask = viewModel::invertMask,
                        onClearMask = viewModel::clearMask,
                        isSmartSelectAvailable = state.isSmartSelectAvailable,
                        smartSelectLabel = stringResource(
                            if (state.isSmartSelecting) R.string.snapotter_smart_selecting else R.string.snapotter_smart_tap_label
                        ),
                        smartSelectPositivePointMode = state.smartSelectPositiveMode,
                        onToggleSmartSelectPointPolarity = viewModel::setSmartSelectPolarity,
                        onSmartSelectTap = viewModel::smartSelectTap,
                        onSmartSelectBox = viewModel::smartSelectBox,
                        onRequestSmartSelectSetup = onOpenModelManager,
                        maskEditingEnabled = pipeline?.supportsMask != false,
                        isBusy = state.isProcessing || state.isSmartSelecting,
                        engineBadgeText = state.resultTierUsed.ifBlank { tierLabel },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (resBmp != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = viewModel::applyResultAsNewSource,
                            enabled = !state.isProcessing && !state.isExporting,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.snapotter_btn_use_result),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        TextButton(
                            onClick = viewModel::clearResultPreview,
                            enabled = !state.isProcessing,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LayersClear,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = stringResource(R.string.snapotter_btn_clear_preview),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            PipelinePickerSection(
                pipelines = state.pipelines,
                visiblePipelines = state.visiblePipelines,
                selectedCategory = state.selectedCategory,
                selectedPipeline = state.selectedPipeline,
                onSelectCategory = viewModel::selectCategory,
                onSelectPipeline = viewModel::selectPipeline,
            )

            val selected = state.selectedPipeline
            if (selected != null && selected.parameters.isNotEmpty()) {
                DynamicParametersCard(
                    pipeline = selected,
                    paramValues = state.paramValues,
                    canRefinePrompt = state.promptRefineTarget != null,
                    isRefiningPrompt = state.isRefiningPrompt,
                    onParamChange = viewModel::updateParamValue,
                    onRefinePrompt = viewModel::refinePromptParameter,
                )
            }

            if (state.isProcessing) {
                ActiveJobProgressCard(
                    pipelineName = selected?.nameUiText?.asString() ?: stringResource(R.string.brand_snapotter),
                    jobStatus = state.activeJobStatus,
                    onCancel = viewModel::cancelExecution,
                )
            } else {
                Button(
                    onClick = viewModel::executeSelectedPipeline,
                    enabled = state.sourceBitmap != null && selected != null && !state.isExporting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = selected?.let {
                            stringResource(R.string.snapotter_btn_run_pipeline, it.nameUiText.asString())
                        } ?: stringResource(R.string.snapotter_btn_select_pipeline),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            state.errorMessage?.asString()?.takeIf { it.isNotBlank() }?.let { err ->
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 24.dp)
                            .padding(12.dp),
                    )
                }
            }

            state.statusMessage?.asString()?.takeIf { it.isNotBlank() }?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 18.dp),
                )
            }

            if (state.resultBitmap != null) {
                SnapOtterExportCard(
                    exportFormat = state.exportFormat,
                    preserveExif = state.preserveExif,
                    isExporting = state.isExporting,
                    exportedUriLabel = state.exportedUri?.toString(),
                    onSelectFormat = viewModel::setExportFormat,
                    onTogglePreserveExif = viewModel::setPreserveExif,
                    onExport = viewModel::exportResult,
                )
            }
        }
    }
}

@Composable
private fun SnapOtterConnectionCard(
    state: SnapOtterStudioUiState,
    tierLabel: String,
    onRetry: () -> Unit,
    onOpenServerSettings: () -> Unit,
) {
    val caps = state.capabilities
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.snapotter_host_label, tierLabel),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val hostMeta = buildList {
                        state.endpointSnapshot.activeBaseUrl?.let { add(it) }
                        caps?.activeDevice?.let { add(it) }
                        if (caps?.vramUsedMb != null && caps.vramTotalMb != null) {
                            add(stringResource(R.string.snapotter_vram_row, caps.vramUsedMb, caps.vramTotalMb))
                        }
                        caps?.discoverySource?.let { add(stringResource(R.string.snapotter_discovery_source, it)) }
                    }.joinToString(" · ")
                    if (hostMeta.isNotBlank()) {
                        Text(
                            text = hostMeta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (!state.hasSavedCredentials) {
                        Text(
                            text = stringResource(R.string.snapotter_setup_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (state.isDiscovering) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            }

            state.discoveryError?.asString()?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.heightIn(min = 18.dp),
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRetry,
                    enabled = state.hasSavedCredentials && !state.isDiscovering && !state.isProcessing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.common_retry_now), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }

                OutlinedButton(
                    onClick = onOpenServerSettings,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.snapotter_btn_configure_server), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun PipelinePickerSection(
    pipelines: List<SnapOtterPipelineSpec>,
    visiblePipelines: List<SnapOtterPipelineSpec>,
    selectedCategory: SnapOtterPipelineCategory?,
    selectedPipeline: SnapOtterPipelineSpec?,
    onSelectCategory: (SnapOtterPipelineCategory?) -> Unit,
    onSelectPipeline: (SnapOtterPipelineSpec) -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.snapotter_pipelines_heading, pipelines.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { onSelectCategory(null) },
                    label = { Text(stringResource(R.string.snapotter_filter_all, pipelines.size)) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                SnapOtterPipelineCategory.entries.forEach { cat ->
                    val count = pipelines.count { it.category == cat }
                    if (count > 0) {
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { onSelectCategory(cat) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.snapotter_filter_cat,
                                        stringResource(cat.displayNameRes),
                                        count
                                    )
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                visiblePipelines.forEach { pipeline ->
                    FilterChip(
                        selected = selectedPipeline?.id == pipeline.id,
                        onClick = { onSelectPipeline(pipeline) },
                        label = {
                            Text(
                                text = pipeline.nameUiText.asString(),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }

            selectedPipeline?.let { pipe ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val pipeDesc = pipe.descriptionUiText.asString()
                    if (pipeDesc.isNotBlank()) {
                        Text(
                            text = pipeDesc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.heightIn(min = 18.dp),
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusChip(
                            label = { Text("${pipe.httpMethod} ${pipe.endpointPath}") },
                        )
                        StatusChip(
                            label = {
                                Text(
                                    stringResource(
                                        when {
                                            pipe.requiresMask -> R.string.snapotter_mask_required
                                            pipe.supportsMask -> R.string.snapotter_mask_optional
                                            else -> R.string.snapotter_whole_image
                                        },
                                    )
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DynamicParametersCard(
    pipeline: SnapOtterPipelineSpec,
    paramValues: Map<String, String>,
    canRefinePrompt: Boolean,
    isRefiningPrompt: Boolean,
    onParamChange: (String, String) -> Unit,
    onRefinePrompt: (String) -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.snapotter_params_heading, pipeline.nameUiText.asString()),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            pipeline.parameters.forEach { spec ->
                val rawValue = paramValues[spec.key] ?: spec.defaultValue
                DynamicParamControl(
                    spec = spec,
                    currentValue = rawValue,
                    canRefinePrompt = canRefinePrompt,
                    isRefiningPrompt = isRefiningPrompt,
                    onChange = { onParamChange(spec.key, it) },
                    onRefinePrompt = { onRefinePrompt(spec.key) },
                )
            }
        }
    }
}

@Composable
private fun DynamicParamControl(
    spec: SnapOtterParamSpec,
    currentValue: String,
    canRefinePrompt: Boolean,
    isRefiningPrompt: Boolean,
    onChange: (String) -> Unit,
    onRefinePrompt: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (spec.type) {
            SnapOtterParamType.BOOLEAN -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f, fill = true)) {
                        Text(
                            text = spec.labelUiText.asString(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        if (spec.description.isNotBlank()) {
                            Text(
                                text = spec.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    SuiteSwitch(
                        checked = currentValue.equals("true", ignoreCase = true) || currentValue == "1",
                        onCheckedChange = { checked -> onChange(checked.toString()) },
                    )
                }
            }

            SnapOtterParamType.FLOAT -> {
                val min = spec.minValue ?: 0f
                val max = (spec.maxValue ?: 1f).coerceAtLeast(min + 0.01f)
                val value = (currentValue.toFloatOrNull() ?: spec.defaultValue.toFloatOrNull() ?: min)
                    .coerceIn(min, max)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = spec.labelUiText.asString(),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = String.format(Locale.US, "%.2f", value),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                SuiteSlider(
                    value = value,
                    onValueChange = { next ->
                        val rounded = (next * 100f).roundToInt() / 100f
                        onChange(rounded.toString())
                    },
                    valueRange = min..max,
                )
            }

            SnapOtterParamType.INT -> {
                val min = (spec.minValue ?: 0f).roundToInt()
                val max = (spec.maxValue ?: 100f).roundToInt().coerceAtLeast(min + 1)
                val value = (currentValue.toIntOrNull() ?: spec.defaultValue.toIntOrNull() ?: min)
                    .coerceIn(min, max)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = spec.labelUiText.asString(),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = value.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                SuiteSlider(
                    value = value.toFloat(),
                    onValueChange = { next -> onChange(next.roundToInt().toString()) },
                    valueRange = min.toFloat()..max.toFloat(),
                )
            }

            SnapOtterParamType.ENUM -> {
                Text(
                    text = spec.labelUiText.asString(),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    spec.options.forEach { option ->
                        FilterChip(
                            selected = currentValue == option,
                            onClick = { onChange(option) },
                            label = { Text(option, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }

            SnapOtterParamType.STRING -> {
                OutlinedTextField(
                    value = currentValue,
                    onValueChange = onChange,
                    label = { Text(spec.labelUiText.asString()) },
                    supportingText = spec.description.takeIf { it.isNotBlank() }?.let { desc ->
                        { Text(desc) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = if (spec.key.contains("prompt", ignoreCase = true)) 2 else 1,
                    maxLines = 4,
                )
                if (canRefinePrompt && spec.key.contains("prompt", ignoreCase = true) &&
                    !spec.key.contains("negative", ignoreCase = true)
                ) {
                    OutlinedButton(
                        onClick = onRefinePrompt,
                        enabled = !isRefiningPrompt,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        if (isRefiningPrompt) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            stringResource(R.string.snapotter_refine_prompt_btn),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveJobProgressCard(
    pipelineName: String,
    jobStatus: com.danielsapps.suite1337.core.ai.snapotter.SnapOtterJobStatus?,
    onCancel: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val phaseLabel = when (jobStatus?.phase) {
                SnapOtterJobPhase.QUEUED -> stringResource(R.string.snapotter_phase_queued)
                SnapOtterJobPhase.RUNNING -> stringResource(R.string.snapotter_phase_running, pipelineName)
                SnapOtterJobPhase.SUCCEEDED -> stringResource(R.string.snapotter_phase_succeeded)
                SnapOtterJobPhase.FAILED -> stringResource(R.string.snapotter_phase_failed)
                SnapOtterJobPhase.CANCELLED -> stringResource(R.string.snapotter_phase_cancelling)
                null -> stringResource(R.string.snapotter_phase_uploading, pipelineName)
            }
            Text(
                text = phaseLabel,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            val progress = jobStatus?.progressFraction
            if (progress != null) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "${(progress * 100f).roundToInt()}% ${jobStatus.statusMessage}".trim(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                if (!jobStatus?.statusMessage.isNullOrBlank()) {
                    Text(
                        text = jobStatus!!.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            OutlinedButton(
                onClick = onCancel,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cancel,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.snapotter_btn_cancel_job), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun SnapOtterExportCard(
    exportFormat: LocalAiExportFormat,
    preserveExif: Boolean,
    isExporting: Boolean,
    exportedUriLabel: String?,
    onSelectFormat: (LocalAiExportFormat) -> Unit,
    onTogglePreserveExif: (Boolean) -> Unit,
    onExport: () -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.snapotter_export_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LocalAiExportFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = exportFormat == fmt,
                        onClick = { onSelectFormat(fmt) },
                        label = { Text(fmt.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.snapotter_preserve_exif),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f, fill = true),
                )
                SuiteSwitch(
                    checked = preserveExif,
                    onCheckedChange = onTogglePreserveExif,
                )
            }
            Button(
                onClick = onExport,
                enabled = !isExporting,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                if (isExporting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        imageVector = Icons.Rounded.SaveAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    stringResource(R.string.snapotter_btn_save_copy),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!exportedUriLabel.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.snapotter_saved_row, exportedUriLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.heightIn(min = 18.dp),
                )
            }
        }
    }
}
