package com.danielsapps.suite1337.ui.workflow

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerScalingMode
import com.danielsapps.suite1337.core.ai.enhancer.FixedScaleMultiplier
import com.danielsapps.suite1337.core.ai.enhancer.TargetResolutionPreset
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.workflow.WorkflowAutoMaskMode
import com.danielsapps.suite1337.core.workflow.WorkflowRemoteFallbackPolicy
import com.danielsapps.suite1337.core.workflow.WorkflowStepSpec
import com.danielsapps.suite1337.core.workflow.WorkflowUploadTargetType
import com.danielsapps.suite1337.ui.ai.enhancer.ZoomSyncedSplitComparisonCanvas
import com.danielsapps.suite1337.ui.components.AppTopBar
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun WorkflowBuilderScreen(
    viewModel: WorkflowBuilderViewModel,
    onBack: () -> Unit,
    onOpenActivityHub: () -> Unit,
    onInspectOutput: ((Uri) -> Unit)? = null,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current

    var showAddStepDialog by remember { mutableStateOf(false) }
    var showSaveAsDialog by remember { mutableStateOf(false) }
    var saveAsNameInput by remember { mutableStateOf("") }

    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
            }
            viewModel.addPhotos(uris)
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.workflow_title),
                subtitle = stringResource(
                    R.string.workflow_header_sub,
                    state.editingSteps.count { it.enabled },
                    state.queuedPhotos.size
                ),
                onBack = onBack,
                actions = {
                    IconButton(onClick = onOpenActivityHub) {
                        Icon(
                            imageVector = Icons.Rounded.Queue,
                            contentDescription = stringResource(R.string.enhancer_activity_cd),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "preset_selector") {
                PresetSelectorCard(
                    state = state,
                    onSelectPreset = viewModel::selectPreset,
                    onNewBlank = viewModel::startNewBlankPreset,
                    onSave = { viewModel.savePreset(null) },
                    onOpenSaveAs = {
                        saveAsNameInput = resources.getString(R.string.workflow_copy_name_suffix, state.editingPresetName)
                        showSaveAsDialog = true
                    },
                    onDelete = viewModel::deleteCurrentCustomPreset,
                )
            }

            item(key = "preset_settings") {
                PresetSettingsCard(
                    state = state,
                    onNameChange = viewModel::updatePresetName,
                    onDescChange = viewModel::updatePresetDescription,
                    onSelectFallback = viewModel::setDefaultFallbackPolicy,
                    onToggleIntermediateExif = viewModel::setPreserveIntermediateExif,
                )
            }

            item(key = "steps_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.workflow_pipeline_chain_heading, state.editingSteps.size),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Button(
                        onClick = { showAddStepDialog = true },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.workflow_add_step_btn), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            itemsIndexed(state.editingSteps, key = { _, step -> step.stepId }) { index, step ->
                WorkflowStepEditorCard(
                    index = index,
                    totalCount = state.editingSteps.size,
                    step = step,
                    state = state,
                    onMoveUp = { viewModel.moveStep(index, -1) },
                    onMoveDown = { viewModel.moveStep(index, +1) },
                    onToggleEnabled = { viewModel.toggleStepEnabled(step.stepId, it) },
                    onRemove = { viewModel.removeStep(step.stepId) },
                    onUpdate = { transform -> viewModel.updateStep(step.stepId, transform) },
                    onRefreshNextcloudTaskTypes = viewModel::refreshNextcloudTaskTypes,
                )
            }

            item(key = "media_and_execution") {
                MediaAndExecutionCard(
                    state = state,
                    onPickPhotos = { multiPhotoPicker.launch(arrayOf("image/*")) },
                    onSelectPhoto = viewModel::selectPhoto,
                    onRemovePhoto = viewModel::removePhoto,
                    onClearPhotos = viewModel::clearPhotos,
                    onRunSingle = viewModel::runSinglePreview,
                    onCancelSingle = viewModel::cancelSingleRun,
                    onEnqueueBatch = { viewModel.enqueueBatchToQueue(onQueued = onOpenActivityHub) },
                    onInspectOutput = onInspectOutput,
                )
            }
        }
    }

    if (showAddStepDialog) {
        AlertDialog(
            onDismissRequest = { showAddStepDialog = false },
            title = { Text(stringResource(R.string.workflow_add_step_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkflowStepAddKind.entries.forEach { kind ->
                        val allowed = when (kind) {
                            WorkflowStepAddKind.LOCAL_AUTO_MASK ->
                                state.settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER) ||
                                    state.settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER)
                            WorkflowStepAddKind.REMOTE_IOPAINT ->
                                state.settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO) &&
                                    RemoteServiceId.IOPAINT in state.configuredRemoteServices
                            WorkflowStepAddKind.REMOTE_SNAPOTTER ->
                                state.settings.isFeatureVisible(AppFeature.IOPAINT_SNAPOTTER) &&
                                    RemoteServiceId.SNAPOTTER in state.configuredRemoteServices
                            WorkflowStepAddKind.AI_ENHANCER_FIXED,
                            WorkflowStepAddKind.AI_ENHANCER_TARGET_MIN ->
                                state.settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)
                            WorkflowStepAddKind.MEDIA_TRANSFORM ->
                                state.settings.isFeatureVisible(AppFeature.MEDIA_STUDIO) ||
                                    state.settings.isFeatureVisible(AppFeature.BATCH_IMAGE)
                            WorkflowStepAddKind.EXIF_SAVE ->
                                state.settings.isFeatureVisible(AppFeature.BATCH_IMAGE)
                            WorkflowStepAddKind.REMOTE_UPLOAD ->
                                state.configuredRemoteServices.any { it.supportsTransferUploads } ||
                                    (state.settings.isFeatureVisible(AppFeature.FOLDER_SYNC) &&
                                        state.availableSyncProfiles.any { prof ->
                                            val sid = RemoteServiceId.fromId(prof.remoteServiceId)
                                            sid != null && sid in state.configuredRemoteServices
                                        })
                            WorkflowStepAddKind.NEXTCLOUD_TASKPROCESSING ->
                                state.settings.isFeatureVisible(AppFeature.NEXTCLOUD_STORAGE) &&
                                    RemoteServiceId.NEXTCLOUD in state.configuredRemoteServices
                            WorkflowStepAddKind.REMOTE_COMFYUI ->
                                RemoteServiceId.COMFYUI in state.configuredRemoteServices
                            WorkflowStepAddKind.REMOTE_SD_FORGE ->
                                RemoteServiceId.SD_WEBUI_FORGE in state.configuredRemoteServices
                        }
                        if (!allowed) return@forEach
                        OutlinedCard(
                            onClick = {
                                viewModel.addStep(kind)
                                showAddStepDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(kind.titleRes),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = stringResource(kind.subtitleRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAddStepDialog = false }) {
                    Text(stringResource(R.string.workflow_close_btn))
                }
            },
        )
    }

    if (showSaveAsDialog) {
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text(stringResource(R.string.workflow_save_preset_title)) },
            text = {
                OutlinedTextField(
                    value = saveAsNameInput,
                    onValueChange = { saveAsNameInput = it },
                    label = { Text(stringResource(R.string.workflow_preset_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.savePreset(saveAsNameInput)
                        showSaveAsDialog = false
                    },
                    enabled = saveAsNameInput.isNotBlank(),
                ) {
                    Text(stringResource(R.string.workflow_save_copy_btn))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAsDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun PresetSelectorCard(
    state: WorkflowBuilderUiState,
    onSelectPreset: (String) -> Unit,
    onNewBlank: () -> Unit,
    onSave: () -> Unit,
    onOpenSaveAs: () -> Unit,
    onDelete: () -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.workflow_presets_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                state.presets.forEach { preset ->
                    FilterChip(
                        selected = preset.id == state.selectedPresetId,
                        onClick = { onSelectPreset(preset.id) },
                        label = { Text(preset.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = onNewBlank,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.NoteAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.workflow_new_btn), maxLines = 2)
                }
                Button(
                    onClick = onSave,
                    enabled = !state.isSelectedBuiltIn || state.hasUnsavedChanges,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (state.isSelectedBuiltIn) R.string.workflow_save_as_new_btn else R.string.workflow_save_btn
                        ),
                        maxLines = 2
                    )
                }
                OutlinedButton(
                    onClick = onOpenSaveAs,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.workflow_save_copy_btn), maxLines = 2)
                }
                if (!state.isSelectedBuiltIn) {
                    TextButton(
                        onClick = onDelete,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(stringResource(R.string.workflow_delete_btn), maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun PresetSettingsCard(
    state: WorkflowBuilderUiState,
    onNameChange: (String) -> Unit,
    onDescChange: (String) -> Unit,
    onSelectFallback: (WorkflowRemoteFallbackPolicy) -> Unit,
    onToggleIntermediateExif: (Boolean) -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = state.editingPresetName,
                onValueChange = onNameChange,
                label = { Text(stringResource(R.string.workflow_preset_name_field)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = state.editingPresetDescription,
                onValueChange = onDescChange,
                label = { Text(stringResource(R.string.workflow_preset_desc_field)) },
                maxLines = 2,
                modifier = Modifier.fillMaxWidth(),
            )
            HorizontalDivider()
            Text(
                text = stringResource(R.string.workflow_unreachable_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                WorkflowRemoteFallbackPolicy.entries.forEach { policy ->
                    FilterChip(
                        selected = state.defaultFallbackPolicy == policy,
                        onClick = { onSelectFallback(policy) },
                        label = { Text(stringResource(policy.labelRes), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            Text(
                text = stringResource(state.defaultFallbackPolicy.descriptionRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.heightIn(min = 18.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.workflow_preserve_exif_steps),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f, fill = true),
                )
                SuiteSwitch(
                    checked = state.preserveIntermediateExif,
                    onCheckedChange = onToggleIntermediateExif,
                )
            }
        }
    }
}

@Composable
private fun WorkflowStepEditorCard(
    index: Int,
    totalCount: Int,
    step: WorkflowStepSpec,
    state: WorkflowBuilderUiState,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onUpdate: ((WorkflowStepSpec) -> WorkflowStepSpec) -> Unit,
    onRefreshNextcloudTaskTypes: () -> Unit = {},
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "${index + 1}. ${step.label}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = true),
                )
                IconButton(onClick = onMoveUp, enabled = index > 0) {
                    Icon(Icons.Rounded.ArrowUpward, contentDescription = stringResource(R.string.workflow_move_up_cd))
                }
                IconButton(onClick = onMoveDown, enabled = index < totalCount - 1) {
                    Icon(Icons.Rounded.ArrowDownward, contentDescription = stringResource(R.string.workflow_move_down_cd))
                }
                SuiteSwitch(checked = step.enabled, onCheckedChange = onToggleEnabled)
                IconButton(onClick = onRemove) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.workflow_remove_step_cd))
                }
            }

            if (step.enabled) {
                HorizontalDivider()
                when (step) {
                    is WorkflowStepSpec.LocalAutoMaskStep -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WorkflowAutoMaskMode.entries.forEach { m ->
                                FilterChip(
                                    selected = step.mode == m,
                                    onClick = { onUpdate { step.copy(mode = m) } },
                                    label = { Text(stringResource(m.labelRes)) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.workflow_step_dilation, step.dilationPx),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = step.dilationPx.toFloat(),
                            onValueChange = { v -> onUpdate { step.copy(dilationPx = v.roundToInt()) } },
                            valueRange = -16f..24f,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.workflow_step_invert_mask),
                                modifier = Modifier.weight(1f, fill = true)
                            )
                            SuiteSwitch(
                                checked = step.invertMask,
                                onCheckedChange = { checked -> onUpdate { step.copy(invertMask = checked) } },
                            )
                        }
                    }

                    is WorkflowStepSpec.RemoteIOPaintStep -> {
                        OutlinedTextField(
                            value = step.prompt,
                            onValueChange = { v -> onUpdate { step.copy(prompt = v) } },
                            label = { Text(stringResource(R.string.workflow_step_iopaint_prompt)) },
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = stringResource(
                                R.string.workflow_step_denoise_steps,
                                step.sdStrength,
                                step.sdSteps
                            ),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        SuiteSlider(
                            value = step.sdStrength,
                            onValueChange = { v -> onUpdate { step.copy(sdStrength = (v * 20).roundToInt() / 20f) } },
                            valueRange = 0.1f..1.0f,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.workflow_step_use_prev_mask),
                                modifier = Modifier.weight(1f, fill = true)
                            )
                            SuiteSwitch(
                                checked = step.useActiveMask,
                                onCheckedChange = { c -> onUpdate { step.copy(useActiveMask = c) } },
                            )
                        }
                    }

                    is WorkflowStepSpec.RemoteSnapOtterStep -> {
                        Text(
                            stringResource(R.string.workflow_step_snapotter_pipeline),
                            style = MaterialTheme.typography.labelMedium
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            state.discoveredSnapOtterPipelines.forEach { pipe ->
                                FilterChip(
                                    selected = step.pipelineId == pipe.id,
                                    onClick = {
                                        onUpdate {
                                            step.copy(
                                                pipelineId = pipe.id,
                                                pipelineName = pipe.name,
                                                categoryId = pipe.category.id,
                                                endpointPath = pipe.endpointPath,
                                                transportId = pipe.transport.name,
                                                requiresMask = pipe.requiresMask,
                                                supportsMask = pipe.supportsMask,
                                                paramValues = pipe.parameters.associate { p -> p.key to p.defaultValue },
                                            )
                                        }
                                    },
                                    label = {
                                        Text(
                                            pipe.nameUiText.asString(),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        val matchedPipe = state.discoveredSnapOtterPipelines.firstOrNull { it.id == step.pipelineId }
                        val promptParam = matchedPipe?.parameters?.firstOrNull {
                            it.key.contains("prompt", ignoreCase = true)
                        }
                        if (promptParam != null) {
                            OutlinedTextField(
                                value = step.paramValues[promptParam.key].orEmpty(),
                                onValueChange = { v ->
                                    onUpdate { step.copy(paramValues = step.paramValues + (promptParam.key to v)) }
                                },
                                label = { Text(promptParam.labelUiText.asString()) },
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    is WorkflowStepSpec.AiEnhancerStep -> {
                        AiEnhancerStepInlineEditor(
                            step = step,
                            onUpdateConfig = { cfgTransform ->
                                onUpdate { step.copy(config = cfgTransform(step.config)) }
                            },
                        )
                    }

                    is WorkflowStepSpec.MediaTransformStep -> {
                        Text(
                            stringResource(R.string.workflow_step_max_edge),
                            style = MaterialTheme.typography.labelMedium
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(null, 4096, 2048, 1280).forEach { edge ->
                                FilterChip(
                                    selected = step.maxLongEdgePx == edge,
                                    onClick = { onUpdate { step.copy(maxLongEdgePx = edge) } },
                                    label = {
                                        Text(
                                            if (edge == null) {
                                                stringResource(R.string.workflow_edge_original)
                                            } else {
                                                stringResource(R.string.workflow_edge_px, edge)
                                            }
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Text(
                            stringResource(R.string.workflow_step_rotate),
                            style = MaterialTheme.typography.labelMedium
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0, 90, 180, 270).forEach { deg ->
                                FilterChip(
                                    selected = step.rotationDegrees == deg,
                                    onClick = { onUpdate { step.copy(rotationDegrees = deg) } },
                                    label = { Text(stringResource(R.string.workflow_step_rotate_deg, deg)) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }

                    is WorkflowStepSpec.ExifSaveStep -> {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LocalAiExportFormat.entries.forEach { fmt ->
                                FilterChip(
                                    selected = step.exportFormat == fmt,
                                    onClick = { onUpdate { step.copy(exportFormat = fmt) } },
                                    label = { Text(fmt.label) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.workflow_step_preserve_exif),
                                modifier = Modifier.weight(1f, fill = true)
                            )
                            SuiteSwitch(
                                checked = step.preserveExtendedExif,
                                onCheckedChange = { c -> onUpdate { step.copy(preserveExtendedExif = c) } },
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                stringResource(R.string.workflow_step_preserve_gps),
                                modifier = Modifier.weight(1f, fill = true)
                            )
                            SuiteSwitch(
                                checked = step.preserveGps,
                                onCheckedChange = { c -> onUpdate { step.copy(preserveGps = c) } },
                            )
                        }
                    }

                    is WorkflowStepSpec.RemoteUploadOrSyncStep -> {
                        val visibleTargets = WorkflowUploadTargetType.entries.filter { tgt ->
                            when (tgt) {
                                WorkflowUploadTargetType.IMMICH -> RemoteServiceId.IMMICH in state.configuredRemoteServices
                                WorkflowUploadTargetType.SMB -> RemoteServiceId.SMB in state.configuredRemoteServices
                                WorkflowUploadTargetType.GOOGLE_DRIVE -> RemoteServiceId.GOOGLE_DRIVE in state.configuredRemoteServices
                                WorkflowUploadTargetType.FOLDER_SYNC_PROFILE ->
                                    state.settings.isFeatureVisible(AppFeature.FOLDER_SYNC) &&
                                        state.availableSyncProfiles.isNotEmpty()
                            }
                        }
                        if (visibleTargets.isEmpty()) {
                            Text(
                                text = stringResource(R.string.workflow_upload_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                visibleTargets.forEach { tgt ->
                                    FilterChip(
                                        selected = step.targetType == tgt,
                                        onClick = { onUpdate { step.copy(targetType = tgt) } },
                                        label = { Text(stringResource(tgt.labelRes)) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                        if (step.targetType == WorkflowUploadTargetType.FOLDER_SYNC_PROFILE) {
                            if (state.availableSyncProfiles.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.workflow_sync_profiles_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    state.availableSyncProfiles.forEach { prof ->
                                        FilterChip(
                                            selected = step.syncProfileId == prof.profileId,
                                            onClick = { onUpdate { step.copy(syncProfileId = prof.profileId) } },
                                            label = { Text(prof.name, maxLines = 2) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = step.remoteFolderPath,
                                onValueChange = { p -> onUpdate { step.copy(remoteFolderPath = p) } },
                                label = { Text(stringResource(R.string.workflow_step_remote_path)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    is WorkflowStepSpec.NextcloudTaskProcessingStep -> {
                        if (state.discoveredNextcloudTaskTypes.isEmpty()) {
                            Text(
                                text = stringResource(R.string.workflow_nc_task_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.workflow_nc_task_type_label),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                state.discoveredNextcloudTaskTypes.forEach { taskSpec ->
                                    FilterChip(
                                        selected = step.taskTypeId == taskSpec.id,
                                        onClick = {
                                            onUpdate {
                                                step.copy(
                                                    taskTypeId = taskSpec.id,
                                                    taskTypeName = taskSpec.name
                                                )
                                            }
                                        },
                                        label = { Text(taskSpec.name, maxLines = 2) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = onRefreshNextcloudTaskTypes,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.workflow_nc_task_refresh_btn))
                        }
                        OutlinedTextField(
                            value = step.promptInput,
                            onValueChange = { p -> onUpdate { step.copy(promptInput = p) } },
                            label = { Text(stringResource(R.string.workflow_nc_task_prompt_label)) },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    is WorkflowStepSpec.RemoteComfyUiStep -> {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        val resources = LocalResources.current
                        var importError by remember(step.stepId) { mutableStateOf<String?>(null) }
                        val workflowPicker = androidx.activity.compose.rememberLauncherForActivityResult(
                            contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
                        ) { uri ->
                            if (uri != null) {
                                runCatching {
                                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                                        ?: error("Empty JSON")
                                    com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiWorkflowNodeBinder.parseAndValidateApiNodes(raw)
                                    val display = uri.lastPathSegment?.substringAfterLast('/') ?: "workflow.json"
                                    importError = null
                                    onUpdate { step.copy(workflowTemplateJson = raw, templateName = display) }
                                }.onFailure {
                                    importError = resources.getString(R.string.ai_comfy_invalid_workflow)
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.ai_comfy_template_custom, step.templateName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { workflowPicker.launch(arrayOf("application/json", "*/*")) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.ai_comfy_import_workflow))
                        }
                        importError?.let { err ->
                            Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedTextField(
                            value = step.positivePrompt,
                            onValueChange = { p -> onUpdate { step.copy(positivePrompt = p) } },
                            label = { Text(stringResource(R.string.iopaint_prompt_label)) },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = step.negativePrompt,
                            onValueChange = { n -> onUpdate { step.copy(negativePrompt = n) } },
                            label = { Text(stringResource(R.string.ai_comfy_negative_prompt_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    is WorkflowStepSpec.RemoteSdWebUiForgeStep -> {
                        OutlinedTextField(
                            value = step.positivePrompt,
                            onValueChange = { p -> onUpdate { step.copy(positivePrompt = p) } },
                            label = { Text(stringResource(R.string.iopaint_prompt_label)) },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = step.negativePrompt,
                            onValueChange = { n -> onUpdate { step.copy(negativePrompt = n) } },
                            label = { Text(stringResource(R.string.ai_comfy_negative_prompt_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = step.checkpointOverride,
                            onValueChange = { c -> onUpdate { step.copy(checkpointOverride = c) } },
                            label = { Text(stringResource(R.string.ai_comfy_checkpoint_label)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiEnhancerStepInlineEditor(
    step: WorkflowStepSpec.AiEnhancerStep,
    onUpdateConfig: ((com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig) -> com.danielsapps.suite1337.core.ai.enhancer.EnhancerJobConfig) -> Unit,
) {
    val cfg = step.config
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.workflow_step_enable_upscale),
            modifier = Modifier.weight(1f, fill = true)
        )
        SuiteSwitch(
            checked = cfg.enableSuperRes,
            onCheckedChange = { en -> onUpdateConfig { it.copy(enableSuperRes = en) } },
        )
    }

    if (cfg.enableSuperRes) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EnhancerScalingMode.entries.forEach { mode ->
                FilterChip(
                    selected = cfg.scalingMode == mode,
                    onClick = { onUpdateConfig { it.copy(scalingMode = mode) } },
                    label = { Text(stringResource(mode.labelRes), maxLines = 2) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }

        if (cfg.scalingMode == EnhancerScalingMode.FIXED_MULTIPLIER) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FixedScaleMultiplier.entries.forEach { mult ->
                    FilterChip(
                        selected = cfg.fixedMultiplier == mult,
                        onClick = { onUpdateConfig { it.copy(fixedMultiplier = mult) } },
                        label = { Text(mult.label) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TargetResolutionPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = cfg.targetPreset == preset,
                        onClick = { onUpdateConfig { it.copy(targetPreset = preset) } },
                        label = { Text(preset.shortLabel, maxLines = 2) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
            if (cfg.targetPreset == TargetResolutionPreset.CUSTOM) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = cfg.customMinWidthPx?.toString().orEmpty(),
                        onValueChange = { raw ->
                            onUpdateConfig { it.copy(customMinWidthPx = raw.toIntOrNull()) }
                        },
                        label = { Text(stringResource(R.string.enhancer_min_width_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = cfg.customMinHeightPx?.toString().orEmpty(),
                        onValueChange = { raw ->
                            onUpdateConfig { it.copy(customMinHeightPx = raw.toIntOrNull()) }
                        },
                        label = { Text(stringResource(R.string.enhancer_min_height_label)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = cfg.enablePortraitEnhance,
            onClick = { onUpdateConfig { it.copy(enablePortraitEnhance = !cfg.enablePortraitEnhance) } },
            label = { Text(stringResource(R.string.workflow_step_portrait_restore)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        FilterChip(
            selected = cfg.enableBwColorize,
            onClick = { onUpdateConfig { it.copy(enableBwColorize = !cfg.enableBwColorize) } },
            label = { Text(stringResource(R.string.workflow_step_bw_colorize)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
        FilterChip(
            selected = cfg.enableBgRemoval,
            onClick = { onUpdateConfig { it.copy(enableBgRemoval = !cfg.enableBgRemoval) } },
            label = { Text(stringResource(R.string.workflow_step_remove_bg)) },
            modifier = Modifier.heightIn(min = 48.dp),
        )
    }
}

@Composable
private fun MediaAndExecutionCard(
    state: WorkflowBuilderUiState,
    onPickPhotos: () -> Unit,
    onSelectPhoto: (Int) -> Unit,
    onRemovePhoto: (Int) -> Unit,
    onClearPhotos: () -> Unit,
    onRunSingle: () -> Unit,
    onCancelSingle: () -> Unit,
    onEnqueueBatch: () -> Unit,
    onInspectOutput: ((Uri) -> Unit)? = null,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.workflow_run_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.heightIn(min = 20.dp),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onPickPhotos,
                    enabled = !state.isRunningSingle,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.workflow_pick_photos_count, state.queuedPhotos.size), maxLines = 2)
                }
                if (state.queuedPhotos.isNotEmpty()) {
                    TextButton(
                        onClick = onClearPhotos,
                        enabled = !state.isRunningSingle,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.common_clear))
                    }
                }
            }

            if (state.queuedPhotos.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    itemsIndexed(state.queuedPhotos, key = { idx, item -> "${idx}_${item.uri}" }) { idx, item ->
                        OutlinedCard(
                            onClick = { onSelectPhoto(idx) },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Column {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (idx == state.selectedPhotoIndex) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${item.width}×${item.height}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = { onRemovePhoto(idx) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.enhancer_remove_cd),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val before = state.beforeBitmap
            val after = state.afterBitmap
            if (before != null && after != null) {
                ZoomSyncedSplitComparisonCanvas(
                    beforeBitmap = before,
                    afterBitmap = after,
                    beforeLabel = stringResource(R.string.workflow_before_label, before.width, before.height),
                    afterLabel = stringResource(R.string.workflow_after_label, after.width, after.height),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (state.isRunningSingle) {
                LinearProgressIndicator(
                    progress = {
                        if (state.activeStepTotal > 0) {
                            (state.activeStepIndex.toFloat() / state.activeStepTotal.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0.2f
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(
                        R.string.workflow_step_progress,
                        state.activeStepIndex,
                        state.activeStepTotal,
                        state.activeStepLabel
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = onCancelSingle,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Rounded.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.workflow_cancel_run_btn))
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onRunSingle,
                        enabled = state.activePhoto != null && state.editingSteps.any { it.enabled },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.workflow_run_active_btn), maxLines = 2)
                    }

                    OutlinedButton(
                        onClick = onEnqueueBatch,
                        enabled = state.queuedPhotos.isNotEmpty() && state.editingSteps.any { it.enabled },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Queue, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(stringResource(R.string.workflow_queue_batch_count, state.queuedPhotos.size), maxLines = 2)
                    }
                }
            }

            state.errorMessage?.asString()?.takeIf { it.isNotBlank() }?.let { err ->
                ElevatedCard(
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            state.lastRunWarnings.takeIf { it.isNotEmpty() }?.let { warnings ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        warnings.forEach { w ->
                            Text(
                                text = stringResource(R.string.workflow_warning_row, w),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                }
            }

            state.statusMessage?.asString()?.takeIf { it.isNotBlank() }?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            state.lastExportedUri?.let { uri ->
                if (onInspectOutput != null) {
                    OutlinedButton(
                        onClick = { onInspectOutput(uri) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.workflow_inspect_result_btn), maxLines = 2)
                    }
                }
            }
        }
    }
}
