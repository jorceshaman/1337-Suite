package com.danielsapps.suite1337.ui.studio.portrait

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import kotlin.math.hypot

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortraitStudioScreen(
    viewModel: PortraitStudioViewModel,
    initialUri: Uri?,
    onOpenModelManager: ((LocalAiCapability) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::loadPhoto)
    }

    LaunchedEffect(initialUri) {
        if (initialUri != null) viewModel.loadPhoto(initialUri)
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.portrait_studio_title),
                subtitle = state.displayName.takeIf { it.isNotBlank() },
                onBack = onBack,
                actions = {
                    if (state.sourceBitmap != null) {
                        IconButton(onClick = viewModel::toggleBeforeAfter) {
                            Icon(
                                Icons.Default.Compare,
                                contentDescription = stringResource(R.string.portrait_action_before_after),
                                tint = if (state.showBefore) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = viewModel::resetAll) {
                            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.portrait_action_reset))
                        }
                        IconButton(onClick = viewModel::exportPhoto, enabled = !state.isExporting) {
                            Icon(Icons.Default.SaveAlt, contentDescription = stringResource(R.string.portrait_action_export))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .navigationBarsPadding()
        ) {
            val activeBmp = if (state.showBefore) state.sourceBitmap else state.previewBitmap
            if (activeBmp == null && !state.isAnalyzing) {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = stringResource(R.string.portrait_empty_prompt),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(stringResource(R.string.portrait_action_pick_photo))
                        }
                    }
                }
                return@Column
            }

            if (state.isAnalyzing || state.isRendering || state.isExporting) {
                if (state.isExporting && state.parallaxProgressPct in 1..99) {
                    LinearProgressIndicator(
                        progress = { state.parallaxProgressPct / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            if (activeBmp != null) {
                val imgAspect = (activeBmp.width.toFloat() / activeBmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.6f, 1.85f)
                PortraitInteractiveCanvas(
                    bitmap = activeBmp,
                    aspectRatio = imgAspect,
                    state = state,
                    viewModel = viewModel,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .heightIn(max = 360.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black)
                )
            }

            // Status badges & missing model CTA
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.isAnalyzing) {
                    Text(stringResource(R.string.portrait_status_analyzing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                } else if (state.isExporting && state.parallaxProgressPct > 0) {
                    Text(stringResource(R.string.portrait_status_parallax_exporting, state.parallaxProgressPct), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatusBadgeChip(
                        text = stringResource(R.string.ai_badge_depth_v2) + if (state.hasDepthV2) " ✓" else " (${stringResource(R.string.ai_badge_offline_fallback)})"
                    )
                    StatusBadgeChip(
                        text = stringResource(R.string.ai_badge_modnet) + if (state.hasModnetMatte) " ✓" else " (${stringResource(R.string.ai_badge_offline_fallback)})"
                    )
                    StatusBadgeChip(
                        text = stringResource(R.string.ai_badge_yunet) + if (state.hasYuNet) " ✓" else " (${stringResource(R.string.ai_badge_offline_fallback)})"
                    )
                    if (state.faceCount > 0) {
                        StatusBadgeChip(text = stringResource(R.string.portrait_faces_detected_fmt, state.faceCount))
                    }
                }

                if ((!state.hasDepthV2 || !state.hasModnetMatte || !state.hasYuNet) && onOpenModelManager != null) {
                    OutlinedButton(
                        onClick = {
                            val missingCap = when {
                                !state.hasDepthV2 -> LocalAiCapability.DEPTH_ESTIMATION
                                !state.hasModnetMatte -> LocalAiCapability.BACKGROUND_REMOVAL
                                else -> LocalAiCapability.FACE_LANDMARKS
                            }
                            onOpenModelManager(missingCap)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Text(" " + stringResource(R.string.ai_action_download_model))
                    }
                }

                state.statusMessage?.let { savedName ->
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.portrait_status_exported, savedName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                val errText = state.errorRes?.let { stringResource(it) } ?: state.errorMessage
                if (errText != null) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (state.errorRes != null) errText else stringResource(R.string.portrait_err_export_failed, errText),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                PrimaryTabRow(selectedTabIndex = state.activeTab.ordinal) {
                    Tab(
                        selected = state.activeTab == PortraitStudioTab.RELIGHT,
                        onClick = { viewModel.selectTab(PortraitStudioTab.RELIGHT) },
                        text = { Text(stringResource(R.string.portrait_tab_relight), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                    Tab(
                        selected = state.activeTab == PortraitStudioTab.BOKEH,
                        onClick = { viewModel.selectTab(PortraitStudioTab.BOKEH) },
                        text = { Text(stringResource(R.string.portrait_tab_bokeh), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                    Tab(
                        selected = state.activeTab == PortraitStudioTab.RETOUCH,
                        onClick = { viewModel.selectTab(PortraitStudioTab.RETOUCH) },
                        text = { Text(stringResource(R.string.portrait_tab_retouch), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }

                when (state.activeTab) {
                    PortraitStudioTab.RELIGHT -> PortraitRelightPanel(state, viewModel)
                    PortraitStudioTab.BOKEH -> PortraitBokehAndParallaxPanel(state, viewModel)
                    PortraitStudioTab.RETOUCH -> PortraitRetouchPanel(
                        state = state,
                        viewModel = viewModel,
                        onOpenGfpganModels = onOpenModelManager?.let { open -> { open(LocalAiCapability.FACE_RESTORATION) } }
                    )
                }
            }
        }
    }
}

@Composable
private fun PortraitInteractiveCanvas(
    bitmap: android.graphics.Bitmap,
    aspectRatio: Float,
    state: PortraitStudioUiState,
    viewModel: PortraitStudioViewModel,
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var draggingLightId by remember { mutableStateOf<Int?>(null) }
    var dragStartNorm by remember { mutableStateOf<Offset?>(null) }
    var dragCurrentNorm by remember { mutableStateOf<Offset?>(null) }

    Box(
        modifier = modifier.aspectRatio(aspectRatio, matchHeightConstraintsFirst = true),
        contentAlignment = Alignment.Center
    ) {
        Image(
            bitmap = imageBitmap,
            contentDescription = state.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(state.activeTab, state.retouchTouchTool, state.editState.lights) {
                    detectTapGestures { offset ->
                        val nx = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val ny = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                        when {
                            state.activeTab == PortraitStudioTab.BOKEH -> viewModel.tapFocusPoint(nx, ny)
                            state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.BLEMISH -> {
                                viewModel.addBlemishTap(nx, ny)
                            }
                            state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.FREEZE -> {
                                viewModel.addFreezeStroke(nx, ny)
                            }
                            state.activeTab == PortraitStudioTab.RELIGHT -> {
                                val nearest = state.editState.lights.minByOrNull { hypot(it.x - nx, it.y - ny) }
                                if (nearest != null && hypot(nearest.x - nx, nearest.y - ny) < 0.14f) {
                                    viewModel.selectLight(nearest.id)
                                }
                            }
                        }
                    }
                }
                .pointerInput(state.activeTab, state.retouchTouchTool, state.editState.lights) {
                    detectDragGestures(
                        onDragStart = { start ->
                            val nx = (start.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val ny = (start.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            if (state.activeTab == PortraitStudioTab.RELIGHT) {
                                val nearest = state.editState.lights.minByOrNull { hypot(it.x - nx, it.y - ny) }
                                if (nearest != null && hypot(nearest.x - nx, nearest.y - ny) < 0.16f) {
                                    draggingLightId = nearest.id
                                    viewModel.selectLight(nearest.id)
                                }
                            } else if (state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.LIQUIFY) {
                                dragStartNorm = Offset(nx, ny)
                                dragCurrentNorm = Offset(nx, ny)
                            } else if (state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.FREEZE) {
                                viewModel.addFreezeStroke(nx, ny)
                            }
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                            val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            draggingLightId?.let { id -> viewModel.dragLightPosition(id, nx, ny) }
                            if (state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.LIQUIFY) {
                                dragCurrentNorm = Offset(nx, ny)
                            } else if (state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.FREEZE) {
                                viewModel.addFreezeStroke(nx, ny)
                            }
                        },
                        onDragEnd = {
                            if (state.activeTab == PortraitStudioTab.RETOUCH && state.retouchTouchTool == RetouchTouchTool.LIQUIFY) {
                                val s = dragStartNorm
                                val e = dragCurrentNorm
                                if (s != null && e != null && hypot(e.x - s.x, e.y - s.y) > 0.005f) {
                                    viewModel.addLiquifyStroke(s.x, s.y, e.x, e.y)
                                }
                            }
                            draggingLightId = null
                            dragStartNorm = null
                            dragCurrentNorm = null
                        },
                        onDragCancel = {
                            draggingLightId = null
                            dragStartNorm = null
                            dragCurrentNorm = null
                        }
                    )
                }
        ) {
            if (state.activeTab == PortraitStudioTab.RELIGHT) {
                state.editState.lights.forEach { light ->
                    val cx = light.x * size.width
                    val cy = light.y * size.height
                    val selected = light.id == state.selectedLightId
                    drawCircle(
                        color = Color(light.colorArgb).copy(alpha = 0.35f),
                        radius = if (selected) 26.dp.toPx() else 20.dp.toPx(),
                        center = Offset(cx, cy)
                    )
                    drawCircle(
                        color = Color(light.colorArgb),
                        radius = 10.dp.toPx(),
                        center = Offset(cx, cy)
                    )
                    drawCircle(
                        color = if (selected) Color.White else Color.Black.copy(alpha = 0.7f),
                        radius = if (selected) 14.dp.toPx() else 11.dp.toPx(),
                        center = Offset(cx, cy),
                        style = Stroke(width = if (selected) 3.dp.toPx() else 1.5.dp.toPx())
                    )
                }
            }
            if (state.activeTab == PortraitStudioTab.BOKEH && state.editState.bokeh.enabled) {
                val fx = state.editState.bokeh.focusX * size.width
                val fy = state.editState.bokeh.focusY * size.height
                drawCircle(Color(0xFFFFD54F), radius = 18.dp.toPx(), center = Offset(fx, fy), style = Stroke(width = 2.dp.toPx()))
                drawCircle(Color(0xFFFFD54F), radius = 3.dp.toPx(), center = Offset(fx, fy))
            }
            if (state.activeTab == PortraitStudioTab.RETOUCH) {
                state.editState.retouch.blemishTaps.forEach { t ->
                    drawCircle(Color(0xFF4FC3F7), radius = 8.dp.toPx(), center = Offset(t.xNorm * size.width, t.yNorm * size.height), style = Stroke(2.dp.toPx()))
                }
                state.editState.retouch.freezeMaskStrokes.forEach { f ->
                    drawCircle(Color(0x5529B6F6), radius = 16.dp.toPx(), center = Offset(f.xNorm * size.width, f.yNorm * size.height))
                }
            }
            val start = dragStartNorm
            val curr = dragCurrentNorm
            if (start != null) {
                val p0 = Offset(start.x * size.width, start.y * size.height)
                drawCircle(Color(0xFFFF7043), radius = 10.dp.toPx(), center = p0, style = Stroke(2.dp.toPx()))
                if (curr != null) {
                    val p1 = Offset(curr.x * size.width, curr.y * size.height)
                    drawLine(Color(0xFFFF7043), start = p0, end = p1, strokeWidth = 3.dp.toPx())
                }
            }
        }
    }
}
