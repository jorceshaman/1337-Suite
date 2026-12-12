package com.danielsapps.suite1337.ui.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Save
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
import androidx.compose.material3.Scaffold
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRegistry
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.ui.ai.components.ActiveAiModelChip
import com.danielsapps.suite1337.ui.ai.components.AiProviderPrivacyBadge
import com.danielsapps.suite1337.ui.components.ResumeStudioDraftBanner
import com.danielsapps.suite1337.ui.ai.components.ModelRequiredGateCard
import com.danielsapps.suite1337.ui.ai.components.UnifiedMaskingCanvas
import com.danielsapps.suite1337.ui.components.AppTopBar
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LocalAiStudioScreen(
    viewModel: LocalAiStudioViewModel,
    onOpenModelManager: ((LocalAiCapability) -> Unit)?,
    onInsertCutoutIntoLayerEditor: ((cutoutUri: Uri, sourcePhotoUri: Uri?) -> Unit)?,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    val pickSourceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.setSourcePhoto(uri)
    }

    val pickBackdropLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.setBackdropGalleryPhoto(uri)
    }

    LaunchedEffect(state.statusMessage, state.errorMessage) {
        val msg = state.errorMessage ?: state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearTransientMessages()
    }

    val activeCap = state.activeCapability
    val activeModel = remember(state.installedModels, state.settings, state.perJobModelOverrides, activeCap) {
        viewModel.resolveActiveModel(activeCap)
    }
    val installedForCap = remember(state.installedModels, activeCap) {
        viewModel.installedModelsFor(activeCap)
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(state.activeTool.titleRes),
                onBack = onBack,
                actions = {
                    ActiveAiModelChip(
                        capability = activeCap,
                        activeModel = activeModel,
                        installedCandidates = installedForCap,
                        isAutoMode = state.settings.aiModelSelectionAuto,
                        perJobOverrideModelId = state.perJobModelOverrides[activeCap],
                        onSelectPerJobOverride = { overrideId ->
                            viewModel.setPerJobModelOverride(activeCap, overrideId)
                        },
                        onOpenModelManager = onOpenModelManager,
                        modifier = Modifier.padding(end = 8.dp)
                    )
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
                .imePadding()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            ResumeStudioDraftBanner(
                draftSummary = state.pendingDraftSummary,
                onResume = viewModel::resumeSavedDraft,
                onDiscard = viewModel::discardSavedDraft,
                isBusy = state.isBusy
            )

            AiProviderPrivacyBadge(
                badge = CloudAiPrivacyGuard.badgeFor(
                    serviceId = null,
                    tierState = null,
                    modelName = activeModel?.spec?.name.orEmpty()
                ),
                modifier = Modifier.fillMaxWidth()
            )

            // Tool Mode Tabs (FlowRow so 2.0x font scale never clips)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LocalAiStudioTool.entries.forEach { tool ->
                    val toolVisible = when (tool) {
                        LocalAiStudioTool.BACKGROUND_REMOVER -> state.settings.isFeatureVisible(AppFeature.LOCAL_AI_BG_REMOVER)
                        LocalAiStudioTool.MAGIC_ERASER -> state.settings.isFeatureVisible(AppFeature.LOCAL_AI_MAGIC_ERASER)
                        LocalAiStudioTool.UPSCALER_AND_FACE -> state.settings.isFeatureVisible(AppFeature.LOCAL_AI_UPSCALER_FACE)
                        LocalAiStudioTool.OFFLINE_OCR -> state.settings.isFeatureVisible(AppFeature.LOCAL_AI_OCR)
                        LocalAiStudioTool.AUTO_TAGGER -> state.settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
                    }
                    if (!toolVisible) return@forEach
                    val unlocked = tool.primaryCapability in state.availableCapabilities ||
                        (tool == LocalAiStudioTool.UPSCALER_AND_FACE && LocalAiCapability.FACE_RESTORATION in state.availableCapabilities)
                    FilterChip(
                        selected = state.activeTool == tool,
                        onClick = { viewModel.selectTool(tool) },
                        label = { Text(stringResource(tool.shortTitleRes)) },
                        leadingIcon = if (!unlocked) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = stringResource(R.string.local_ai_model_required_cd),
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        } else null,
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Pick or Change Photo Card
            if (state.sourcePreviewBitmap == null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoLibrary,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(40.dp)
                        )
                        Text(
                            text = stringResource(R.string.local_ai_empty_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.local_ai_empty_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = {
                                pickSourceLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.local_ai_btn_choose_photo))
                        }
                    }
                }
            } else {
                val srcBmp = state.sourcePreviewBitmap!!
                val usesUnifiedCanvas = state.activeTool == LocalAiStudioTool.MAGIC_ERASER ||
                    ((state.activeTool == LocalAiStudioTool.BACKGROUND_REMOVER ||
                        state.activeTool == LocalAiStudioTool.UPSCALER_AND_FACE) &&
                        state.resultPreviewBitmap != null)

                if (usesUnifiedCanvas) {
                    val isEraserMasking = state.activeTool == LocalAiStudioTool.MAGIC_ERASER &&
                        state.isCurrentCapabilityReady
                    UnifiedMaskingCanvas(
                        sourceBitmap = srcBmp,
                        resultBitmap = state.resultPreviewBitmap,
                        maskHistory = state.maskHistory,
                        activeTool = state.activeMaskTool,
                        onSelectTool = viewModel::selectMaskTool,
                        brushRadiusNormalized = state.brushRadiusNormalized,
                        onBrushRadiusChange = viewModel::setBrushRadiusNormalized,
                        featherPx = state.maskFeatherPx,
                        onFeatherPxChange = viewModel::setMaskFeatherPx,
                        dilationPx = state.maskDilationPx,
                        onDilationPxChange = viewModel::setMaskDilationPx,
                        onCommitMaskOperation = viewModel::commitMaskOperation,
                        onUndo = viewModel::undoEraseStroke,
                        onRedo = viewModel::redoEraseStroke,
                        onInvertMask = viewModel::invertEraseMask,
                        onClearMask = viewModel::clearEraseMask,
                        isSmartSelectAvailable = state.isTapSelectAvailable,
                        smartSelectLabel = stringResource(R.string.local_ai_sam_tap_label),
                        smartSelectPositivePointMode = state.smartSelectPositiveMode,
                        onToggleSmartSelectPointPolarity = viewModel::setSmartSelectPositiveMode,
                        onSmartSelectTap = { nx, ny, positive ->
                            viewModel.runTapSelectAt(nx, ny, positive)
                        },
                        onSmartSelectBox = viewModel::runBoxSelect,
                        onRequestSmartSelectSetup = onOpenModelManager?.let { openMgr ->
                            { openMgr(LocalAiCapability.SMART_TAP_SELECT) }
                        },
                        maskEditingEnabled = isEraserMasking,
                        isBusy = state.isBusy,
                        engineBadgeText = activeModel?.spec?.name
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = {
                                pickSourceLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.local_ai_btn_change_photo))
                        }
                    }
                } else {
                    // Active Preview Canvas (Background Remover pre-cutout, Upscale pre-run, OCR overlays, Auto-Tagger)
                    StudioPreviewStage(state = state)

                    // Quick source controls row
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = {
                                pickSourceLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(stringResource(R.string.local_ai_btn_change_photo))
                        }
                        if (state.resultPreviewBitmap != null) {
                            FilterChip(
                                selected = state.showBeforeComparison,
                                onClick = { viewModel.toggleBeforeComparison(!state.showBeforeComparison) },
                                label = {
                                    Text(
                                        stringResource(
                                            if (state.showBeforeComparison) {
                                                R.string.local_ai_compare_showing
                                            } else {
                                                R.string.local_ai_compare_original
                                            }
                                        )
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Compare, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }

            // Busy progress banner
            if (state.isBusy) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = state.progressMessage?.asString() ?: stringResource(R.string.local_ai_running_default),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (state.progressPercent in 1..99) {
                            LinearProgressIndicator(
                                progress = { state.progressPercent / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }

            state.lastInferenceSummary?.let { summary ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = summary.asString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            // Strict Capability Gating check for current tool
            if (!state.isCurrentCapabilityReady) {
                ModelRequiredGateCard(
                    capability = activeCap,
                    onOpenModelManager = onOpenModelManager
                )
            } else {
                when (state.activeTool) {
                    LocalAiStudioTool.BACKGROUND_REMOVER -> {
                        BackgroundRemoverControls(
                            state = state,
                            onRunCutout = viewModel::runBackgroundRemoval,
                            onFeatherChange = viewModel::setFeatherPx,
                            onExpandShrinkChange = viewModel::setExpandShrinkPx,
                            onBackdropMode = viewModel::setBackdropMode,
                            onSolidColor = viewModel::setBackdropSolidColor,
                            onGradientIndex = viewModel::setBackdropGradientIndex,
                            onBlurRadius = viewModel::setBackdropBlurRadius,
                            onPickBackdropPhoto = {
                                pickBackdropLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onExport = viewModel::exportResult,
                            onInsertAsLayer = onInsertCutoutIntoLayerEditor?.let { insertLayer ->
                                {
                                    viewModel.prepareCutoutLayerForEditor { cutoutUri ->
                                        insertLayer(cutoutUri, state.sourceUri)
                                    }
                                }
                            }
                        )
                    }

                    LocalAiStudioTool.MAGIC_ERASER -> {
                        MagicEraserActions(
                            state = state,
                            onRunErase = viewModel::runMagicEraser,
                            onExport = viewModel::exportResult
                        )
                    }

                    LocalAiStudioTool.UPSCALER_AND_FACE -> {
                        UpscalerAndFaceControls(
                            state = state,
                            onSelectSubMode = viewModel::selectUpscaleSubMode,
                            onFaceStrengthChange = viewModel::setFaceRestoreStrength,
                            onRun = viewModel::runUpscaleOrFaceRestore,
                            onExport = viewModel::exportResult
                        )
                    }

                    LocalAiStudioTool.OFFLINE_OCR -> {
                        OfflineOcrControls(
                            state = state,
                            onRunOcr = viewModel::runOfflineOcr,
                            onCopyText = { text -> copyToClipboard(context, text) }
                        )
                    }

                    LocalAiStudioTool.AUTO_TAGGER -> {
                        AutoTaggerControls(
                            state = state,
                            onRunAutoTag = viewModel::runAutoTagPhoto
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioPreviewStage(
    state: LocalAiStudioUiState
) {
    val activeBitmap = if (state.showBeforeComparison || state.resultPreviewBitmap == null) {
        state.sourcePreviewBitmap
    } else {
        state.resultPreviewBitmap
    } ?: return

    val aspect = (activeBitmap.width.toFloat() / activeBitmap.height.toFloat()).coerceIn(0.6f, 1.85f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
    ) {
        // Checkerboard background for transparent PNG/WebP previews
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cell = 14.dp.toPx()
            val cols = (size.width / cell).toInt() + 1
            val rows = (size.height / cell).toInt() + 1
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val color = if ((r + c) % 2 == 0) Color(0xFFE2E8F0) else Color(0xFFCBD5E1)
                    drawRect(
                        color = color,
                        topLeft = Offset(c * cell, r * cell),
                        size = Size(cell, cell)
                    )
                }
            }
        }

        Image(
            bitmap = activeBitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.local_ai_preview_cd),
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )

        // Offline OCR bounding boxes overlay
        if (state.activeTool == LocalAiStudioTool.OFFLINE_OCR && state.ocrResult != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                state.ocrResult.regions.forEach { region ->
                    val left = region.leftNorm * size.width
                    val top = region.topNorm * size.height
                    val w = ((region.rightNorm - region.leftNorm) * size.width).coerceAtLeast(4f)
                    val h = ((region.bottomNorm - region.topNorm) * size.height).coerceAtLeast(4f)
                    drawRect(
                        color = Color(0x3338BDF8),
                        topLeft = Offset(left, top),
                        size = Size(w, h)
                    )
                    drawRect(
                        color = Color(0xFF0284C7),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundRemoverControls(
    state: LocalAiStudioUiState,
    onRunCutout: () -> Unit,
    onFeatherChange: (Int) -> Unit,
    onExpandShrinkChange: (Int) -> Unit,
    onBackdropMode: (BackdropMode) -> Unit,
    onSolidColor: (Int) -> Unit,
    onGradientIndex: (Int) -> Unit,
    onBlurRadius: (Int) -> Unit,
    onPickBackdropPhoto: () -> Unit,
    onExport: (LocalAiExportFormat) -> Unit,
    onInsertAsLayer: (() -> Unit)?
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onRunCutout,
            enabled = state.sourceUri != null && !state.isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                stringResource(
                    if (state.cutoutMaskReady) {
                        R.string.local_ai_btn_rerun_cutout
                    } else {
                        R.string.local_ai_btn_run_cutout_full
                    }
                )
            )
        }

        if (state.cutoutMaskReady) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        stringResource(R.string.local_ai_edge_refinement),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )

                    Column {
                        Text(
                            text = stringResource(R.string.local_ai_slider_feather, state.featherPx),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = state.featherPx.toFloat(),
                            onValueChange = { onFeatherChange(it.roundToInt()) },
                            valueRange = 0f..24f
                        )
                    }

                    Column {
                        val sign = if (state.expandShrinkPx > 0) "+" else ""
                        Text(
                            text = stringResource(R.string.local_ai_slider_expand_signed, sign, state.expandShrinkPx),
                            style = MaterialTheme.typography.labelMedium
                        )
                        SuiteSlider(
                            value = state.expandShrinkPx.toFloat(),
                            onValueChange = { onExpandShrinkChange(it.roundToInt()) },
                            valueRange = -16f..16f
                        )
                    }

                    Text(
                        stringResource(R.string.local_ai_custom_backdrop),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BackdropMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.backdropMode == mode,
                                onClick = {
                                    if (mode == BackdropMode.GALLERY_PHOTO) onPickBackdropPhoto()
                                    else onBackdropMode(mode)
                                },
                                label = { Text(stringResource(mode.labelRes)) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }

                    when (state.backdropMode) {
                        BackdropMode.SOLID -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LocalAiStudioViewModel.SOLID_COLOR_SWATCHES.forEach { argb ->
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable { onSolidColor(argb) }
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(Color(argb))
                                                .border(
                                                    width = if (state.backdropSolidArgb == argb) 3.dp else 1.dp,
                                                    color = if (state.backdropSolidArgb == argb) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else MaterialTheme.colorScheme.outline,
                                                    shape = CircleShape
                                                )
                                        )
                                    }
                                }
                            }
                        }

                        BackdropMode.GRADIENT -> {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LocalAiStudioViewModel.GRADIENT_PRESETS.forEachIndexed { idx, (start, end) ->
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onGradientIndex(idx) }
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp, 36.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    Brush.linearGradient(listOf(Color(start), Color(end)))
                                                )
                                                .border(
                                                    width = if (state.backdropGradientIndex == idx) 3.dp else 1.dp,
                                                    color = if (state.backdropGradientIndex == idx) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else MaterialTheme.colorScheme.outline,
                                                    shape = RoundedCornerShape(8.dp)
                                                )
                                        )
                                    }
                                }
                            }
                        }

                        BackdropMode.BLURRED -> {
                            Column {
                                Text(
                                    text = stringResource(R.string.local_ai_slider_blur_strength, state.backdropBlurRadius),
                                    style = MaterialTheme.typography.labelMedium
                                )
                                SuiteSlider(
                                    value = state.backdropBlurRadius.toFloat(),
                                    onValueChange = { onBlurRadius(it.roundToInt()) },
                                    valueRange = 4f..36f
                                )
                            }
                        }

                        BackdropMode.GALLERY_PHOTO -> {
                            OutlinedButton(
                                onClick = onPickBackdropPhoto,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.local_ai_pick_gallery_backdrop))
                            }
                        }

                        BackdropMode.TRANSPARENT -> Unit
                    }
                }
            }

            // Export & Insert as Layer actions
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (onInsertAsLayer != null) {
                    Button(
                        onClick = onInsertAsLayer,
                        enabled = !state.isBusy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(stringResource(R.string.local_ai_btn_insert_layer))
                    }
                }
                OutlinedButton(
                    onClick = { onExport(LocalAiExportFormat.PNG) },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.local_ai_btn_export_png))
                }
                OutlinedButton(
                    onClick = { onExport(LocalAiExportFormat.WEBP) },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.local_ai_btn_export_webp))
                }
                if (state.backdropMode != BackdropMode.TRANSPARENT) {
                    OutlinedButton(
                        onClick = { onExport(LocalAiExportFormat.JPEG) },
                        enabled = !state.isBusy,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.local_ai_btn_export_jpeg))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MagicEraserActions(
    state: LocalAiStudioUiState,
    onRunErase: () -> Unit,
    onExport: (LocalAiExportFormat) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.local_ai_eraser_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = onRunErase,
            enabled = state.sourceUri != null && !state.isBusy && state.maskHistory.hasOperations,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text(stringResource(R.string.local_ai_btn_erase_object))
        }

        if (state.resultPreviewBitmap != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onExport(LocalAiExportFormat.JPEG) },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.local_ai_btn_save_jpeg))
                }
                OutlinedButton(
                    onClick = { onExport(LocalAiExportFormat.PNG) },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.local_ai_btn_save_png))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpscalerAndFaceControls(
    state: LocalAiStudioUiState,
    onSelectSubMode: (UpscaleSubMode) -> Unit,
    onFaceStrengthChange: (Float) -> Unit,
    onRun: () -> Unit,
    onExport: (LocalAiExportFormat) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            UpscaleSubMode.entries.forEach { subMode ->
                val available = subMode.capability in state.availableCapabilities
                FilterChip(
                    selected = state.upscaleSubMode == subMode,
                    onClick = { onSelectSubMode(subMode) },
                    label = { Text(stringResource(subMode.labelRes)) },
                    leadingIcon = if (!available) {
                        {
                            Icon(
                                Icons.Default.Lock,
                                contentDescription = stringResource(R.string.local_ai_model_required_cd),
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    } else null,
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (state.upscaleSubMode == UpscaleSubMode.FACE_RESTORE) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = stringResource(
                            R.string.local_ai_face_blend_strength,
                            (state.faceRestoreStrength * 100f).roundToInt()
                        ),
                        style = MaterialTheme.typography.labelMedium
                    )
                    SuiteSlider(
                        value = state.faceRestoreStrength,
                        onValueChange = onFaceStrengthChange,
                        valueRange = 0.2f..1.0f
                    )
                }
            }
        }

        Text(
            text = stringResource(R.string.local_ai_tiled_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = onRun,
            enabled = state.sourceUri != null && !state.isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.size(8.dp))
            Text(stringResource(R.string.local_ai_btn_run_submode, stringResource(state.upscaleSubMode.labelRes)))
        }

        if (state.resultPreviewBitmap != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { onExport(LocalAiExportFormat.PNG) },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(stringResource(R.string.local_ai_btn_save_lossless_png))
                }
                OutlinedButton(
                    onClick = { onExport(LocalAiExportFormat.JPEG) },
                    enabled = !state.isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.local_ai_btn_save_jpeg))
                }
            }
        }
    }
}

@Composable
private fun OfflineOcrControls(
    state: LocalAiStudioUiState,
    onRunOcr: () -> Unit,
    onCopyText: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onRunOcr,
            enabled = state.sourceUri != null && !state.isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Text(stringResource(R.string.local_ai_btn_extract_ocr))
        }

        val ocr = state.ocrResult
        if (ocr != null) {
            if (ocr.regions.isEmpty()) {
                Text(
                    text = stringResource(R.string.local_ai_ocr_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                OutlinedButton(
                    onClick = { onCopyText(ocr.fullText) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(stringResource(R.string.local_ai_btn_copy_all_ocr, ocr.regions.size))
                }

                ocr.regions.forEach { region ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onCopyText(region.text) }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = region.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = stringResource(
                                        R.string.local_ai_ocr_confidence,
                                        (region.confidence * 100f).roundToInt()
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { onCopyText(region.text) }) {
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = stringResource(R.string.local_ai_copy_text_cd)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutoTaggerControls(
    state: LocalAiStudioUiState,
    onRunAutoTag: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(
            onClick = onRunAutoTag,
            enabled = state.sourceUri != null && !state.isBusy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Text(stringResource(R.string.local_ai_btn_auto_tag_save))
        }

        val tagged = state.autoTagResult
        if (tagged != null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(
                            R.string.local_ai_tags_saved_summary,
                            tagged.tags.size,
                            tagged.modelName,
                            tagged.inferenceMs
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        tagged.tags.forEach { scored ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.local_ai_tag_conf_pill,
                                        scored.tag,
                                        (scored.confidence * 100f).roundToInt()
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.local_ai_clip_label_ocr), text))
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun ModelRequiredGateLargeFontPreview() {
    MaterialTheme {
        Column(modifier = Modifier.padding(16.dp)) {
            ModelRequiredGateCard(
                capability = LocalAiCapability.OBJECT_ERASE_INPAINT,
                compatibleModels = LocalAiModelRegistry.compatibleModelsFor(LocalAiCapability.OBJECT_ERASE_INPAINT),
                onOpenModelManager = {}
            )
        }
    }
}
