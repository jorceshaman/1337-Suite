package com.danielsapps.suite1337.ui.ai.vision

import com.danielsapps.suite1337.ui.components.StatusChip
import android.content.ClipData
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionTaskKind
import com.danielsapps.suite1337.core.ai.remote.comfyui.ComfyUiWorkflowNodeBinder
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.ui.ai.components.AiExecutionTargetSelectorRow
import com.danielsapps.suite1337.ui.ai.components.AiProviderPrivacyBadge
import com.danielsapps.suite1337.ui.ai.components.CloudQuotaBlockedDialog
import com.danielsapps.suite1337.ui.ai.components.ProtectedMediaSessionOverrideDialog
import com.danielsapps.suite1337.ui.ai.components.UnifiedMaskingCanvas
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteFilterChip
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VisionAndCloudAiStudioScreen(
    viewModel: VisionAndCloudAiStudioViewModel,
    initialImageUri: Uri? = null,
    initialBucketId: String? = null,
    onBack: (() -> Unit)? = null,
    onOpenAiSettings: () -> Unit,
    onOpenActivityQuotas: () -> Unit,
    onOpenSecurityVault: () -> Unit,
    onOpenIOPaintWithPrompt: ((String, String, Uri?) -> Unit)? = null
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val clipboardScope = rememberCoroutineScope()
    val context = LocalContext.current

    val workflowJsonPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
                val displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "workflow.json"
                viewModel.importComfyWorkflowJson(raw, displayName)
            }
        }
    }

    LaunchedEffect(initialImageUri) {
        if (initialImageUri != null && state.sourceUri != initialImageUri) {
            viewModel.loadImage(initialImageUri, initialBucketId)
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.loadImage(uri)
        }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.vision_studio_title),
                subtitle = state.activeBadge.titleUiText?.asString() ?: state.activeBadge.title,
                onBack = onBack,
                actions = {
                    IconButton(onClick = onOpenAiSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = stringResource(R.string.vision_settings_cd)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Clear Provider Privacy Tier Badge
            AiProviderPrivacyBadge(
                badge = state.activeBadge,
                modifier = Modifier.fillMaxWidth()
            )

            if (state.policySnapshot.hardBlockCloudAi) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.vision_hard_block_banner),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Tab switcher (Cloud Image Studio only rendered when opted in & configured)
            val tabs = buildList {
                add(VisionStudioTab.VISION_ANALYZE)
                add(VisionStudioTab.PROMPT_REFINE)
                if (state.isAnyCloudImageProviderReady) {
                    add(VisionStudioTab.CLOUD_IMAGE_EDIT)
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                tabs.forEach { tab ->
                    FilterChip(
                        selected = state.activeTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        label = { Text(stringResource(tab.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Provider selection row
            if (state.activeTab != VisionStudioTab.CLOUD_IMAGE_EDIT) {
                AiExecutionTargetSelectorRow(
                    availableTargets = state.availableTargets,
                    selectedTarget = state.selectedTarget,
                    onSelectTarget = viewModel::selectTarget
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.availableCloudImageTargets.forEach { target ->
                        SuiteFilterChip(
                            selected = state.selectedSelfHostedDiffusion == null && state.selectedCloudImageTarget == target,
                            onClick = {
                                viewModel.selectSelfHostedDiffusion(null)
                                viewModel.selectCloudImageTarget(target)
                            },
                            label = { Text(stringResource(target.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    state.selfHostedDiffusionServices.forEach { svc ->
                        val labelRes = if (svc == RemoteServiceId.COMFYUI) {
                            R.string.ai_provider_comfyui
                        } else {
                            R.string.ai_provider_sd_forge
                        }
                        SuiteFilterChip(
                            selected = state.selectedSelfHostedDiffusion == svc,
                            onClick = { viewModel.selectSelfHostedDiffusion(svc) },
                            label = { Text(stringResource(labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            // Optional Model Refresh & Selection Row (hidden for ComfyUI / Forge which use dedicated workflow/checkpoint pickers)
            if ((state.selectedTarget != AiExecutionTarget.ON_DEVICE && state.activeTab != VisionStudioTab.CLOUD_IMAGE_EDIT) ||
                (state.activeTab == VisionStudioTab.CLOUD_IMAGE_EDIT && state.selectedSelfHostedDiffusion == null)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = state.selectedModelOverride,
                        onValueChange = viewModel::setSelectedModelOverride,
                        label = { Text(stringResource(R.string.vision_model_override_label)) },
                        placeholder = { Text(stringResource(R.string.vision_model_override_hint)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = viewModel::refreshModels,
                        enabled = !state.isBusy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(4.dp))
                        Text(stringResource(R.string.vision_models_btn))
                    }
                }

                if (state.fetchedModels.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.fetchedModels.take(12).forEach { model ->
                            FilterChip(
                                selected = state.selectedModelOverride == model.id,
                                onClick = { viewModel.setSelectedModelOverride(model.id) },
                                label = { Text(model.displayName) }
                            )
                        }
                    }
                }
            }

            if (state.isBusy) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = state.progressMessage?.asString() ?: stringResource(R.string.vision_working_default),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = viewModel::cancelActiveTask) {
                                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            state.errorMessage?.asString()?.takeIf { it.isNotBlank() }?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            state.statusMessage?.asString()?.takeIf { it.isNotBlank() }?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            when (state.activeTab) {
                VisionStudioTab.VISION_ANALYZE -> {
                    VisionInspectSection(
                        state = state,
                        onPickPhoto = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        onSelectTask = viewModel::selectTaskKind,
                        onCustomPromptChange = viewModel::setCustomVisionPrompt,
                        onRunAnalyze = { viewModel.runVisionAnalysis(persistToGalleryDb = true) },
                        onCopyOcr = { ocr ->
                            clipboardScope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", ocr)))
                            }
                        }
                    )
                }
                VisionStudioTab.PROMPT_REFINE -> {
                    PromptRefineSection(
                        state = state,
                        onDraftChange = viewModel::setDraftPrompt,
                        onNegativeChange = viewModel::setNegativeHint,
                        onRunRefine = viewModel::runPromptRefinement,
                        onCopyRefined = { txt ->
                            clipboardScope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("", txt)))
                            }
                        },
                        onSendToIOPaint = onOpenIOPaintWithPrompt?.let { openIoPaint ->
                            { pos, neg -> openIoPaint(pos, neg, state.sourceUri) }
                        }
                    )
                }
                VisionStudioTab.CLOUD_IMAGE_EDIT -> {
                    CloudImageEditSection(
                        state = state,
                        onPickPhoto = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        },
                        onPromptChange = viewModel::setCloudImagePrompt,
                        onSelectMaskTool = viewModel::selectMaskTool,
                        onBrushRadiusChange = viewModel::setBrushRadius,
                        onFeatherChange = viewModel::setFeatherPx,
                        onDilationChange = viewModel::setDilationPx,
                        onCommitMask = viewModel::commitMaskOperation,
                        onUndoMask = viewModel::undoMask,
                        onRedoMask = viewModel::redoMask,
                        onInvertMask = viewModel::invertMask,
                        onClearMask = viewModel::clearMask,
                        onToggleSamPolarity = viewModel::setSmartSelectPolarity,
                        onSamTap = viewModel::runSmartSelectTap,
                        onSamBox = viewModel::runSmartSelectBox,
                        onRunCloudImage = viewModel::runCloudImageGenerateOrEdit,
                        onSelectExportFormat = viewModel::setExportFormat,
                        onSaveResult = viewModel::saveResultNonDestructively,
                        onNegativePromptChange = viewModel::setDiffusionNegativePrompt,
                        onStepsChange = viewModel::setDiffusionSteps,
                        onCfgScaleChange = viewModel::setDiffusionCfgScale,
                        onDenoiseStrengthChange = viewModel::setDiffusionDenoiseStrength,
                        onSelectForgeCheckpoint = viewModel::selectForgeCheckpoint,
                        onUseBuiltInComfyTemplate = viewModel::useBuiltInComfyTemplate,
                        onImportComfyWorkflow = {
                            workflowJsonPicker.launch(arrayOf("application/json", "text/plain", "*/*"))
                        }
                    )
                }
            }
        }
    }

    state.quotaBlockPrompt?.let { q ->
        CloudQuotaBlockedDialog(
            serviceId = q.serviceId,
            reason = q.reason,
            capMetric = q.capMetric,
            usedValue = q.usedValue,
            capValue = q.capValue,
            onUseLocalOrSelfHosted = viewModel::fallbackToLocalOrSelfHosted,
            onOpenQuotaSettings = {
                viewModel.dismissQuotaBlockPrompt()
                onOpenActivityQuotas()
            },
            onDismiss = viewModel::dismissQuotaBlockPrompt
        )
    }

    state.privacyOverridePrompt?.let { p ->
        ProtectedMediaSessionOverrideDialog(
            reason = p.reason,
            requiresUnlock = p.requiresUnlock,
            itemLabel = p.itemLabel,
            onUnlockVault = {
                viewModel.dismissPrivacyOverridePrompt()
                onOpenSecurityVault()
            },
            onUseLocalOrSelfHosted = viewModel::fallbackToLocalOrSelfHosted,
            onGrantSingleSessionOverride = viewModel::grantSessionOverrideAndRetry,
            onDismiss = viewModel::dismissPrivacyOverridePrompt
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisionInspectSection(
    state: VisionAndCloudAiStudioUiState,
    onPickPhoto: () -> Unit,
    onSelectTask: (AiVisionTaskKind) -> Unit,
    onCustomPromptChange: (String) -> Unit,
    onRunAnalyze: () -> Unit,
    onCopyOcr: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedButton(
            onClick = onPickPhoto,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(state.sourceDisplayName.ifBlank { stringResource(R.string.vision_pick_photo_btn) })
        }
        Button(
            onClick = onRunAnalyze,
            enabled = !state.isBusy && state.sourceBitmap != null,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(stringResource(R.string.vision_analyze_btn))
        }
    }

    state.sourceBitmap?.let { bmp ->
        val aspect = (bmp.width.toFloat() / bmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.6f, 2.0f)
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = stringResource(R.string.vision_selected_photo_cd),
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(12.dp))
        )
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        listOf(
            AiVisionTaskKind.FULL_ENRICHMENT,
            AiVisionTaskKind.AUTO_TAGS,
            AiVisionTaskKind.SEARCH_CAPTION,
            AiVisionTaskKind.OCR_EXTRACT
        ).forEach { kind ->
            FilterChip(
                selected = state.selectedTaskKind == kind,
                onClick = { onSelectTask(kind) },
                label = { Text(stringResource(kind.labelRes)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }

    OutlinedTextField(
        value = state.customVisionPrompt,
        onValueChange = onCustomPromptChange,
        label = { Text(stringResource(R.string.vision_instruction_label)) },
        modifier = Modifier.fillMaxWidth(),
        minLines = 2
    )

    state.analysisResult?.let { res ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AiProviderPrivacyBadge(badge = res.badge, showSubtitle = false)
                Text(
                    text = stringResource(
                        R.string.vision_tokens_summary,
                        res.tokenUsage.promptTokens,
                        res.tokenUsage.outputTokens,
                        res.tokenUsage.totalTokens
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (res.description.isNotBlank()) {
                    Text(
                        stringResource(R.string.vision_search_desc_heading),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(res.description, style = MaterialTheme.typography.bodyMedium)
                }
                if (res.tags.isNotEmpty()) {
                    Text(
                        stringResource(R.string.vision_extracted_tags_heading, res.tags.size),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        res.tags.forEach { tag ->
                            StatusChip(label = { Text("#$tag") })
                        }
                    }
                }
                if (res.ocrText.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.vision_ocr_heading),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        IconButton(onClick = { onCopyOcr(res.ocrText) }) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.vision_copy_ocr_cd)
                            )
                        }
                    }
                    Text(res.ocrText, style = MaterialTheme.typography.bodySmall)
                }
                res.suggestedFilenameStem?.let { stem ->
                    Text(
                        text = stringResource(R.string.vision_suggested_filename, stem),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptRefineSection(
    state: VisionAndCloudAiStudioUiState,
    onDraftChange: (String) -> Unit,
    onNegativeChange: (String) -> Unit,
    onRunRefine: () -> Unit,
    onCopyRefined: (String) -> Unit,
    onSendToIOPaint: ((String, String) -> Unit)? = null
) {
    OutlinedTextField(
        value = state.draftPrompt,
        onValueChange = onDraftChange,
        label = { Text(stringResource(R.string.vision_prompt_draft_label)) },
        minLines = 3,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = state.negativeHint,
        onValueChange = onNegativeChange,
        label = { Text(stringResource(R.string.vision_prompt_neg_label)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Button(
        onClick = onRunRefine,
        enabled = !state.isBusy && state.draftPrompt.isNotBlank(),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text(stringResource(R.string.vision_refine_btn))
    }

    state.refinementResult?.let { ref ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiProviderPrivacyBadge(badge = ref.badge, showSubtitle = false)
                Text(
                    stringResource(R.string.vision_refined_prompt_heading),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(ref.positivePrompt, style = MaterialTheme.typography.bodyMedium)
                if (ref.negativePrompt.isNotBlank()) {
                    Text(
                        stringResource(R.string.vision_suggested_neg_heading),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(ref.negativePrompt, style = MaterialTheme.typography.bodySmall)
                }
                if (ref.notes.isNotBlank()) {
                    Text(ref.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onCopyRefined(ref.positivePrompt) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(4.dp))
                        Text(stringResource(R.string.vision_copy_btn))
                    }
                    if (onSendToIOPaint != null) {
                        Button(
                            onClick = { onSendToIOPaint(ref.positivePrompt, ref.negativePrompt) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.vision_open_iopaint_btn))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudImageEditSection(
    state: VisionAndCloudAiStudioUiState,
    onPickPhoto: () -> Unit,
    onPromptChange: (String) -> Unit,
    onSelectMaskTool: (com.danielsapps.suite1337.core.ai.masking.MaskTool) -> Unit,
    onBrushRadiusChange: (Float) -> Unit,
    onFeatherChange: (Int) -> Unit,
    onDilationChange: (Int) -> Unit,
    onCommitMask: (com.danielsapps.suite1337.core.ai.masking.MaskOperation) -> Unit,
    onUndoMask: () -> Unit,
    onRedoMask: () -> Unit,
    onInvertMask: () -> Unit,
    onClearMask: () -> Unit,
    onToggleSamPolarity: (Boolean) -> Unit,
    onSamTap: (Float, Float, Boolean) -> Unit,
    onSamBox: (com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect) -> Unit,
    onRunCloudImage: () -> Unit,
    onSelectExportFormat: (LocalAiExportFormat) -> Unit,
    onSaveResult: () -> Unit,
    onNegativePromptChange: (String) -> Unit,
    onStepsChange: (Int) -> Unit,
    onCfgScaleChange: (Float) -> Unit,
    onDenoiseStrengthChange: (Float) -> Unit,
    onSelectForgeCheckpoint: (String) -> Unit,
    onUseBuiltInComfyTemplate: (String, String) -> Unit,
    onImportComfyWorkflow: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = onPickPhoto,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(if (state.sourceBitmap == null) stringResource(R.string.vision_opt_source_photo) else state.sourceDisplayName)
        }
    }

    // Reuses the shared UnifiedMaskingCanvas across Local ONNX, IOPaint, and Opt-In Cloud BYOK
    state.sourceBitmap?.let { src ->
        UnifiedMaskingCanvas(
            sourceBitmap = src,
            resultBitmap = state.resultBitmap,
            maskHistory = state.maskHistory,
            activeTool = state.activeMaskTool,
            onSelectTool = onSelectMaskTool,
            brushRadiusNormalized = state.brushRadiusNormalized,
            onBrushRadiusChange = onBrushRadiusChange,
            featherPx = state.maskFeatherPx,
            onFeatherPxChange = onFeatherChange,
            dilationPx = state.maskDilationPx,
            onDilationPxChange = onDilationChange,
            onCommitMaskOperation = onCommitMask,
            onUndo = onUndoMask,
            onRedo = onRedoMask,
            onInvertMask = onInvertMask,
            onClearMask = onClearMask,
            isSmartSelectAvailable = state.isLocalSamInstalled,
            smartSelectLabel = stringResource(R.string.local_ai_sam_tap_label),
            smartSelectPositivePointMode = state.smartSelectPositiveMode,
            onToggleSmartSelectPointPolarity = onToggleSamPolarity,
            onSmartSelectTap = onSamTap,
            onSmartSelectBox = onSamBox,
            isBusy = state.isBusy,
            engineBadgeText = stringResource(state.activeBadge.tier.shortBadgeRes),
            liveProgressLabel = state.liveProgressLabel,
            vramTelemetryLabel = state.diffusionVramLabel
        )
    } ?: state.resultBitmap?.let { generated ->
        val aspect = (generated.width.toFloat() / generated.height.coerceAtLeast(1).toFloat()).coerceIn(0.6f, 1.85f)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(12.dp))
        ) {
            Image(
                bitmap = generated.asImageBitmap(),
                contentDescription = stringResource(R.string.vision_generated_img_cd),
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    if (state.sourceBitmap == null && state.selectedSelfHostedDiffusion != null &&
        (!state.diffusionVramLabel.isNullOrBlank() || !state.liveProgressLabel.isNullOrBlank())
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            state.diffusionVramLabel?.let { StatusChip(label = { Text(it) }) }
            state.liveProgressLabel?.let { StatusChip(label = { Text(it) }) }
        }
    }

    val selfHostedSvc = state.selectedSelfHostedDiffusion
    if (selfHostedSvc == RemoteServiceId.COMFYUI) {
        val txt2ImgLabel = stringResource(R.string.ai_comfy_template_txt2img)
        val img2ImgLabel = stringResource(R.string.ai_comfy_template_img2img)
        val inpaintLabel = stringResource(R.string.ai_comfy_template_inpaint)
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.ai_comfy_template_label),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SuiteFilterChip(
                        selected = state.comfyWorkflowTemplateJson == ComfyUiWorkflowNodeBinder.DEFAULT_TXT2IMG_API_JSON,
                        onClick = { onUseBuiltInComfyTemplate(ComfyUiWorkflowNodeBinder.DEFAULT_TXT2IMG_API_JSON, txt2ImgLabel) },
                        label = { Text(txt2ImgLabel) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    SuiteFilterChip(
                        selected = state.comfyWorkflowTemplateJson == ComfyUiWorkflowNodeBinder.DEFAULT_IMG2IMG_API_JSON,
                        onClick = { onUseBuiltInComfyTemplate(ComfyUiWorkflowNodeBinder.DEFAULT_IMG2IMG_API_JSON, img2ImgLabel) },
                        label = { Text(img2ImgLabel) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    SuiteFilterChip(
                        selected = state.comfyWorkflowTemplateJson == ComfyUiWorkflowNodeBinder.DEFAULT_INPAINT_API_JSON,
                        onClick = { onUseBuiltInComfyTemplate(ComfyUiWorkflowNodeBinder.DEFAULT_INPAINT_API_JSON, inpaintLabel) },
                        label = { Text(inpaintLabel) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                OutlinedButton(
                    onClick = onImportComfyWorkflow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.ai_comfy_import_workflow))
                }
                if (state.comfyTemplateName.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.ai_comfy_template_custom, state.comfyTemplateName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (state.comfyBoundSummary.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.ai_comfy_nodes_bound, state.comfyBoundSummary),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    } else if (selfHostedSvc == RemoteServiceId.SD_WEBUI_FORGE && state.forgeModels.isNotEmpty()) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.ai_comfy_checkpoint_label),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    state.forgeModels.take(12).forEach { model ->
                        SuiteFilterChip(
                            selected = state.selectedForgeCheckpoint == model.title,
                            onClick = { onSelectForgeCheckpoint(model.title) },
                            label = { Text(model.modelName.ifBlank { model.title }) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }
        }
    }

    OutlinedTextField(
        value = state.cloudImagePrompt,
        onValueChange = onPromptChange,
        label = {
            Text(
                stringResource(
                    if (state.sourceBitmap == null) {
                        R.string.vision_gen_prompt_label
                    } else {
                        R.string.vision_edit_prompt_label
                    }
                )
            )
        },
        minLines = 2,
        modifier = Modifier.fillMaxWidth()
    )

    if (selfHostedSvc != null) {
        OutlinedTextField(
            value = state.diffusionNegativePrompt,
            onValueChange = onNegativePromptChange,
            label = { Text(stringResource(R.string.ai_comfy_negative_prompt_label)) },
            minLines = 1,
            modifier = Modifier.fillMaxWidth()
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = stringResource(R.string.ai_comfy_steps_label, state.diffusionSteps),
                style = MaterialTheme.typography.bodySmall
            )
            SuiteSlider(
                value = state.diffusionSteps.toFloat(),
                onValueChange = { onStepsChange(it.toInt()) },
                valueRange = 1f..80f
            )
            Text(
                text = stringResource(R.string.ai_comfy_cfg_label, String.format(Locale.US, "%.1f", state.diffusionCfgScale)),
                style = MaterialTheme.typography.bodySmall
            )
            SuiteSlider(
                value = state.diffusionCfgScale,
                onValueChange = onCfgScaleChange,
                valueRange = 1f..20f
            )
            if (state.sourceBitmap != null) {
                Text(
                    text = stringResource(R.string.ai_comfy_denoise_label, String.format(Locale.US, "%.2f", state.diffusionDenoiseStrength)),
                    style = MaterialTheme.typography.bodySmall
                )
                SuiteSlider(
                    value = state.diffusionDenoiseStrength,
                    onValueChange = onDenoiseStrengthChange,
                    valueRange = 0.05f..1.0f
                )
            }
        }
    }

    Button(
        onClick = onRunCloudImage,
        enabled = !state.isBusy && state.cloudImagePrompt.isNotBlank(),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) {
        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text(
            stringResource(
                if (state.sourceBitmap == null) {
                    R.string.vision_btn_generate_cloud
                } else {
                    R.string.vision_btn_edit_cloud
                }
            )
        )
    }

    if (state.resultBitmap != null) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LocalAiExportFormat.entries.forEach { fmt ->
                FilterChip(
                    selected = state.exportFormat == fmt,
                    onClick = { onSelectExportFormat(fmt) },
                    label = { Text(fmt.name) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        Button(
            onClick = onSaveResult,
            enabled = !state.isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(stringResource(R.string.vision_export_copy_btn))
        }
    }
}
