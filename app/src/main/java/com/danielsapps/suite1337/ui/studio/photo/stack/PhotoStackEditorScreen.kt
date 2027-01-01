package com.danielsapps.suite1337.ui.studio.photo.stack

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.photo.stack.BwOpticalFilter
import com.danielsapps.suite1337.core.studio.photo.stack.CreativeLookFamily
import com.danielsapps.suite1337.core.studio.photo.stack.DoubleExposureBlendMode
import com.danielsapps.suite1337.core.studio.photo.stack.HdrScapeStyle
import com.danielsapps.suite1337.core.studio.photo.stack.LensBlurShape
import com.danielsapps.suite1337.core.studio.photo.stack.MotionBlurMode
import com.danielsapps.suite1337.core.studio.photo.stack.PerspectiveMode
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoFrameStyle
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolPayload
import com.danielsapps.suite1337.core.studio.photo.stack.SmartFillMode
import com.danielsapps.suite1337.core.studio.photo.stack.StackBrushStrength
import com.danielsapps.suite1337.ui.components.SuiteSlider
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoStackEditorScreen(
    viewModel: PhotoStackEditorViewModel,
    initialUri: Uri?,
    initialLookPayload: String? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(initialUri, initialLookPayload) {
        if (initialUri != null) viewModel.initialize(initialUri.toString(), initialLookPayload)
    }

    LaunchedEffect(state.statusText, state.errorText) {
        val msg = state.errorText ?: state.statusText ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatus()
    }

    val overlayPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::setDoubleExposureOverlayUri)
    }

    BackHandler(enabled = state.mode != PhotoEditorMode.ROOT) {
        viewModel.cancelActiveTool()
    }

    Scaffold(
        containerColor = Color.Black,
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.navigationBarsPadding()) },
        topBar = {
            Surface(color = Color(0xFF101012), modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { if (state.mode == PhotoEditorMode.ROOT) onBack() else viewModel.cancelActiveTool() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back), tint = Color.White)
                    }
                    Text(
                        text = state.displayName.ifBlank { stringResource(R.string.pstack_screen_title) },
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = viewModel::undo, enabled = state.undoDepth > 0 && state.mode == PhotoEditorMode.ROOT) {
                        Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.pstack_action_undo), tint = if (state.undoDepth > 0) Color.White else Color.Gray)
                    }
                    IconButton(onClick = viewModel::redo, enabled = state.redoDepth > 0 && state.mode == PhotoEditorMode.ROOT) {
                        Icon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.pstack_action_redo), tint = if (state.redoDepth > 0) Color.White else Color.Gray)
                    }
                    // Hold-to-Compare Original button
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        viewModel.setShowOriginalCompare(true)
                                        tryAwaitRelease()
                                        viewModel.setShowOriginalCompare(false)
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Compare, stringResource(R.string.pstack_action_compare_hold), tint = if (state.showOriginalCompare) Color(0xFF29B6F6) else Color.White)
                    }
                    IconButton(onClick = { viewModel.setShowStackDrawer(true) }) {
                        Icon(Icons.Default.Layers, stringResource(R.string.pstack_action_view_stack), tint = if (state.stack.steps.isNotEmpty()) Color(0xFF80D8FF) else Color.White)
                    }
                }
            }
        },
        bottomBar = {
            Surface(color = Color(0xFF101012), modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                when (state.mode) {
                    PhotoEditorMode.ROOT -> RootDeck(
                        state = state,
                        onSelectLook = viewModel::applyLookRecipe,
                        onOpenQrScanner = { viewModel.setShowQrScanner(true) },
                        onOpenTools = { viewModel.setShowToolsSheet(true) },
                        onOpenStack = { viewModel.setShowStackDrawer(true) },
                        onOpenExport = { viewModel.setShowExportSheet(true) }
                    )
                    PhotoEditorMode.EDITING_TOOL -> ToolEditDeck(
                        state = state,
                        onSelectParam = viewModel::selectParamIndex,
                        onUpdatePayload = viewModel::updateDraftPayload,
                        onPickOverlay = { overlayPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onAutoHorizon = viewModel::runAutoHorizon,
                        onToggleWbDropper = viewModel::toggleWbEyedropper,
                        onToggleMaskPreview = viewModel::toggleControlPointMaskPreview,
                        onDeleteUPoint = viewModel::deleteSelectedControlPoint,
                        onSetHealRadius = viewModel::setHealBrushRadius,
                        onToggleHealAi = viewModel::toggleHealAiInpaint,
                        onUndoHealStroke = viewModel::undoLastHealStroke,
                        onCancel = viewModel::cancelActiveTool,
                        onApply = viewModel::commitActiveTool
                    )
                    PhotoEditorMode.STACK_BRUSH_MASK -> StackBrushDeck(
                        session = state.brushSession,
                        onStrengthChange = viewModel::updateBrushStrength,
                        onRadiusChange = viewModel::updateBrushRadius,
                        onToggleOverlay = viewModel::toggleBrushOverlay,
                        onInvert = viewModel::invertBrushMask,
                        onCancel = viewModel::cancelActiveTool,
                        onApply = viewModel::commitStackBrush
                    )
                }
            }
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).background(Color.Black)) {
            if (state.isRendering || state.isExporting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.pendingDraftRestore != null) {
                BannerRow(
                    text = stringResource(R.string.pstack_banner_draft_found),
                    primaryLabel = stringResource(R.string.pstack_action_restore),
                    onPrimary = viewModel::restorePendingDraft,
                    onDismiss = viewModel::dismissPendingDraft
                )
            }
            state.pendingIncomingLook?.let { look ->
                BannerRow(
                    text = stringResource(R.string.pstack_banner_incoming_look, look.name),
                    primaryLabel = stringResource(R.string.pstack_action_apply),
                    onPrimary = viewModel::applyPendingIncomingLook,
                    onDismiss = viewModel::dismissPendingIncomingLook
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (state.isLoading) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                } else {
                    PhotoStackCanvasOverlay(
                        state = state,
                        onSelectParamIndex = viewModel::selectParamIndex,
                        onUpdateDraftPayload = viewModel::updateDraftPayload,
                        onTapUPoint = viewModel::addOrSelectControlPoint,
                        onMoveUPoint = viewModel::moveSelectedControlPoint,
                        onScaleUPointRadius = viewModel::scaleSelectedControlPointRadius,
                        onAddHealStroke = viewModel::addHealStroke,
                        onSampleWb = viewModel::sampleWhiteBalanceAt,
                        onPaintMaskStroke = viewModel::paintMaskStroke
                    )
                }
            }
        }
    }

    if (state.showStackDrawer) {
        PhotoEditStackSheet(
            stack = state.stack,
            defaultLookName = state.displayName.substringBeforeLast('.'),
            onToggleEnabled = viewModel::toggleStepEnabled,
            onOpacityChange = viewModel::setStepOpacity,
            onEditStep = viewModel::editExistingStep,
            onOpenBrushMask = viewModel::openStackBrush,
            onMoveStep = viewModel::moveStep,
            onDeleteStep = viewModel::deleteStep,
            onSaveLook = viewModel::saveCurrentAsLook,
            onShareQrCard = viewModel::openQrCardForCurrentStack,
            onSaveSidecar = viewModel::saveSidecarOnly,
            onDismiss = { viewModel.setShowStackDrawer(false) }
        )
    }
    if (state.showToolsSheet) {
        PhotoToolsGridSheet(
            onSelectTool = viewModel::openNewTool,
            onDismiss = { viewModel.setShowToolsSheet(false) }
        )
    }
    if (state.showExportSheet) {
        PhotoStackExportSheet(
            state = state,
            onUpdate = viewModel::updateExportConfig,
            onExportNow = viewModel::exportFullResolution,
            onDismiss = { viewModel.setShowExportSheet(false) }
        )
    }
    state.qrCardRecipe?.let { recipe ->
        PhotoLookQrCardSheet(recipe = recipe, onDismiss = viewModel::dismissQrCard)
    }
    if (state.showQrScannerSheet) {
        PhotoLookQrScannerSheet(
            onLookDecoded = { recipe ->
                viewModel.setShowQrScanner(false)
                viewModel.applyLookRecipe(recipe)
            },
            onDismiss = { viewModel.setShowQrScanner(false) }
        )
    }
}

@Composable
private fun BannerRow(text: String, primaryLabel: String, onPrimary: () -> Unit, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_dismiss)) }
            Button(onClick = onPrimary, modifier = Modifier.heightIn(min = 48.dp)) { Text(primaryLabel) }
        }
    }
}

@Composable
private fun RootDeck(
    state: PhotoStackEditorUiState,
    onSelectLook: (com.danielsapps.suite1337.core.studio.photo.stack.PhotoLookRecipe) -> Unit,
    onOpenQrScanner: () -> Unit,
    onOpenTools: () -> Unit,
    onOpenStack: () -> Unit,
    onOpenExport: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Horizontal Looks recipe strip
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AssistChip(
                onClick = onOpenQrScanner,
                leadingIcon = { Icon(Icons.Default.QrCodeScanner, null, modifier = Modifier.size(18.dp)) },
                label = { Text(stringResource(R.string.pstack_action_scan_qr_look), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            state.allLooks.forEach { look ->
                FilterChip(
                    selected = false,
                    onClick = { onSelectLook(look) },
                    label = { Text(look.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        // Bottom 3-tab primary bar: Tools, Stack, Export
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            TextButton(onClick = onOpenTools, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Default.Tune, null, tint = Color.White)
                Text(" " + stringResource(R.string.pstack_tab_tools), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onOpenStack, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Default.Layers, null, tint = Color(0xFF80D8FF))
                Text(" " + stringResource(R.string.pstack_tab_stack_count, state.stack.steps.size), color = Color(0xFF80D8FF), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(onClick = onOpenExport, enabled = !state.isExporting, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Icon(Icons.Default.SaveAlt, null, tint = Color.White)
                Text(" " + stringResource(R.string.pstack_tab_export), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolEditDeck(
    state: PhotoStackEditorUiState,
    onSelectParam: (Int) -> Unit,
    onUpdatePayload: ((PhotoToolPayload) -> PhotoToolPayload) -> Unit,
    onPickOverlay: () -> Unit,
    onAutoHorizon: () -> Unit,
    onToggleWbDropper: () -> Unit,
    onToggleMaskPreview: () -> Unit,
    onDeleteUPoint: () -> Unit,
    onSetHealRadius: (Float) -> Unit,
    onToggleHealAi: () -> Unit,
    onUndoHealStroke: () -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit
) {
    val payload = state.draftPayload ?: return
    val params = remember(payload.toolKind, state.selectedControlPointId, (payload as? PhotoToolPayload.SelectiveUPoint)?.points?.size) {
        PhotoToolUiRegistry.paramsFor(payload, state.selectedControlPointId)
    }
    val activeParam = params.getOrNull(state.activeParamIndex.coerceIn(0, (params.size - 1).coerceAtLeast(0)))

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Tool-specific mode strip
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (payload) {
                is PhotoToolPayload.SelectiveUPoint -> {
                    Text(stringResource(R.string.pstack_upoint_hint, payload.points.size), color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    FilterChip(
                        selected = state.showControlPointMaskPreview,
                        onClick = onToggleMaskPreview,
                        leadingIcon = { Icon(Icons.Default.Visibility, null, Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.pstack_upoint_mask_toggle)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    if (state.selectedControlPointId != null) {
                        AssistChip(
                            onClick = onDeleteUPoint,
                            leadingIcon = { Icon(Icons.Default.Delete, null, Modifier.size(16.dp)) },
                            label = { Text(stringResource(R.string.pstack_action_delete)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                is PhotoToolPayload.Healing -> {
                    FilterChip(
                        selected = payload.useOnnxAiInpaint,
                        onClick = onToggleHealAi,
                        enabled = state.isOnnxInpaintAvailable,
                        leadingIcon = { Icon(Icons.Default.AutoFixHigh, null, Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.pstack_heal_ai_toggle)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    AssistChip(onClick = onUndoHealStroke, label = { Text(stringResource(R.string.pstack_action_undo)) }, modifier = Modifier.heightIn(min = 48.dp))
                    SuiteSlider(value = state.healBrushRadiusNorm, onValueChange = onSetHealRadius, valueRange = 0.01f..0.12f, modifier = Modifier.fillMaxWidth())
                }
                is PhotoToolPayload.WhiteBalance -> {
                    FilterChip(
                        selected = state.isWbEyedropperActive,
                        onClick = onToggleWbDropper,
                        leadingIcon = { Icon(Icons.Default.Colorize, null, Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.pstack_wb_eyedropper)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                is PhotoToolPayload.Perspective -> {
                    PerspectiveMode.entries.forEach { m ->
                        FilterChip(selected = payload.mode == m, onClick = { onUpdatePayload { (it as PhotoToolPayload.Perspective).copy(mode = m) } }, label = { Text(m.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                    SmartFillMode.entries.forEach { fm ->
                        FilterChip(selected = payload.fillMode == fm, onClick = { onUpdatePayload { (it as PhotoToolPayload.Perspective).copy(fillMode = fm) } }, label = { Text(fm.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                    AssistChip(onClick = onAutoHorizon, label = { Text(stringResource(R.string.pstack_auto_horizon)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
                is PhotoToolPayload.ExpandCanvas -> {
                    SmartFillMode.entries.forEach { fm ->
                        FilterChip(selected = payload.fillMode == fm, onClick = { onUpdatePayload { (it as PhotoToolPayload.ExpandCanvas).copy(fillMode = fm) } }, label = { Text(fm.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.LensBlur -> {
                    LensBlurShape.entries.forEach { sh ->
                        FilterChip(selected = payload.shape == sh, onClick = { onUpdatePayload { (it as PhotoToolPayload.LensBlur).copy(shape = sh) } }, label = { Text(sh.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.MotionBlur -> {
                    MotionBlurMode.entries.forEach { md ->
                        FilterChip(selected = payload.mode == md, onClick = { onUpdatePayload { (it as PhotoToolPayload.MotionBlur).copy(mode = md) } }, label = { Text(md.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.HdrScape -> {
                    HdrScapeStyle.entries.forEach { st ->
                        FilterChip(selected = payload.style == st, onClick = { onUpdatePayload { (it as PhotoToolPayload.HdrScape).copy(style = st) } }, label = { Text(st.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.CreativeLook -> if (payload.family == CreativeLookFamily.BW_OPTICAL) {
                    BwOpticalFilter.entries.forEach { f ->
                        FilterChip(selected = payload.bwFilter == f, onClick = { onUpdatePayload { (it as PhotoToolPayload.CreativeLook).copy(bwFilter = f) } }, label = { Text(f.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.FrameBorder -> {
                    PhotoFrameStyle.entries.forEach { st ->
                        FilterChip(selected = payload.style == st, onClick = { onUpdatePayload { (it as PhotoToolPayload.FrameBorder).copy(style = st) } }, label = { Text(st.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.DoubleExposure -> {
                    AssistChip(
                        onClick = onPickOverlay,
                        leadingIcon = { Icon(Icons.Default.AddPhotoAlternate, null, Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.pstack_double_exp_pick_image)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                    DoubleExposureBlendMode.entries.forEach { bm ->
                        FilterChip(selected = payload.blendMode == bm, onClick = { onUpdatePayload { (it as PhotoToolPayload.DoubleExposure).copy(blendMode = bm) } }, label = { Text(bm.name) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                is PhotoToolPayload.HslMixer,
                is PhotoToolPayload.ColorWheels,
                is PhotoToolPayload.RgbCurves,
                is PhotoToolPayload.LocalMasks -> PhotoStackLightroomToolDeck(payload, onUpdatePayload)
                else -> Unit
            }
        }

        // Parameter chips (accessible alternative to vertical swipe gesture) + active slider
        if (params.isNotEmpty() && activeParam != null) {
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                params.forEachIndexed { idx, p ->
                    FilterChip(
                        selected = idx == state.activeParamIndex,
                        onClick = { onSelectParam(idx) },
                        label = { Text(stringResource(p.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            val curVal = activeParam.getter(payload)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(String.format(Locale.US, "%+.0f", curVal), color = Color(0xFF80D8FF), style = MaterialTheme.typography.labelMedium)
                SuiteSlider(
                    value = curVal,
                    onValueChange = { v -> onUpdatePayload { activeParam.setter(it, v) } },
                    valueRange = activeParam.min..activeParam.max,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Cancel / Tool Title / Apply
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(onClick = onCancel) { Icon(Icons.Default.Close, stringResource(R.string.common_cancel), tint = Color.White) }
            Text(stringResource(PhotoToolUiRegistry.toolLabelRes(payload.toolKind)), color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onApply) { Icon(Icons.Default.Check, stringResource(R.string.pstack_action_apply), tint = Color(0xFF29B6F6)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StackBrushDeck(
    session: ActiveBrushSession?,
    onStrengthChange: (StackBrushStrength) -> Unit,
    onRadiusChange: (Float) -> Unit,
    onToggleOverlay: () -> Unit,
    onInvert: () -> Unit,
    onCancel: () -> Unit,
    onApply: () -> Unit
) {
    if (session == null) return
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StackBrushStrength.entries.forEach { st ->
                FilterChip(selected = session.strength == st, onClick = { onStrengthChange(st) }, label = { Text("${st.percent}%") }, modifier = Modifier.heightIn(min = 48.dp))
            }
            FilterChip(selected = session.showRedOverlay, onClick = onToggleOverlay, leadingIcon = { Icon(Icons.Default.Visibility, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.pstack_brush_overlay)) }, modifier = Modifier.heightIn(min = 48.dp))
            OutlinedButton(onClick = onInvert, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.Flip, null, Modifier.size(16.dp))
                Text(" " + stringResource(R.string.pstack_brush_invert))
            }
        }
        SuiteSlider(value = session.brushRadiusNorm, onValueChange = onRadiusChange, valueRange = 0.02f..0.2f, modifier = Modifier.fillMaxWidth())
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            IconButton(onClick = onCancel) { Icon(Icons.Default.Close, stringResource(R.string.common_cancel), tint = Color.White) }
            Text(stringResource(R.string.pstack_brush_title), color = Color.White, fontWeight = FontWeight.SemiBold)
            IconButton(onClick = onApply) { Icon(Icons.Default.Check, stringResource(R.string.pstack_action_apply), tint = Color(0xFF29B6F6)) }
        }
    }
}
