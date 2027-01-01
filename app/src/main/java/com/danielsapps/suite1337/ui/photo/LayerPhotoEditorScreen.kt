package com.danielsapps.suite1337.ui.photo

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.media.photo.NormalizedPoint
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.ResumeStudioDraftBanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LayerPhotoEditorScreen(
    viewModel: LayerPhotoEditorViewModel,
    initialBaseUri: Uri? = null,
    initialOverlayUri: Uri? = null,
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onOpenAiCutout: ((Uri?) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val histogramWorkspace = remember { HistogramWorkspace() }
    var histogramGen by remember { mutableLongStateOf(0L) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(initialBaseUri, initialOverlayUri) {
        when {
            initialBaseUri != null && state.project == null -> {
                if (initialOverlayUri != null) viewModel.queueOverlayIfPending(initialOverlayUri)
                viewModel.loadBasePhoto(initialBaseUri)
            }
            initialBaseUri == null && initialOverlayUri != null && state.project == null -> {
                viewModel.startTransparentCanvasWithOverlay(initialOverlayUri)
            }
            initialOverlayUri != null -> viewModel.queueOverlayIfPending(initialOverlayUri)
        }
    }

    LaunchedEffect(state.compositePreview, state.showHistogram) {
        val bmp = state.compositePreview
        if (state.showHistogram && bmp != null && !bmp.isRecycled) {
            val ok = withContext(Dispatchers.Default) { LiveHistogramAnalyzer.analyzeBitmap(bmp, histogramWorkspace) }
            if (ok) histogramGen = histogramWorkspace.generation
        }
    }
    LaunchedEffect(state.snapVerticalGuideX, state.snapHorizontalGuideY) {
        if (state.snapVerticalGuideX != null || state.snapHorizontalGuideY != null) {
            kotlinx.coroutines.delay(650L)
            viewModel.clearSnapGuides()
        }
    }

    val basePhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(viewModel::loadBasePhoto) }
    val baseDocPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::loadBasePhoto) }
    val overlayPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { viewModel.addImageOverlay(it) } }
    val cutoutDocPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { viewModel.addImageOverlay(it, isSubjectCutout = true) } }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::importLut) }
    val fontPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::importCustomFontForSelected) }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.layer_studio_title),
                onBack = onBack,
                actions = {
                    if (state.project != null) {
                        IconButton(onClick = viewModel::undo, enabled = state.canUndo) {
                            Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.pstack_action_undo))
                        }
                        IconButton(onClick = viewModel::redo, enabled = state.canRedo) {
                            Icon(Icons.AutoMirrored.Filled.Redo, stringResource(R.string.pstack_action_redo))
                        }
                        IconButton(onClick = viewModel::saveProjectAs1337Layers, enabled = !state.isExporting) {
                            Icon(Icons.Default.Save, stringResource(R.string.layer_save_project_btn))
                        }
                        IconButton(onClick = viewModel::toggleHistogram) {
                            Icon(Icons.Default.BarChart, stringResource(R.string.hist_toggle_cd))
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
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            state.pendingDraftSummary?.takeIf { state.project == null }?.let { summary ->
                ResumeStudioDraftBanner(draftSummary = summary, onResume = viewModel::resumeSavedDraft, onDiscard = viewModel::discardSavedDraft)
            }

            if (state.project == null) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Layers, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                        Text(stringResource(R.string.layer_studio_intro_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(stringResource(R.string.layer_studio_intro_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { basePhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.layer_studio_open_base))
                            }
                            OutlinedButton(onClick = { baseDocPicker.launch(arrayOf("*/*")) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.layer_open_project_btn))
                            }
                        }
                    }
                }
                return@Column
            }

            // Live canvas with transparency checkerboard & magnetic snap guides
            val bmp = state.compositePreview
            val aspect = ((state.sourceWidthPx.toFloat() / state.sourceHeightPx.coerceAtLeast(1)).takeIf { it > 0f } ?: 1f).coerceIn(0.6f, 1.9f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(12.dp))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(state.activeTab, state.selectedLayerId, state.maskBrushReveal, state.maskBrushRadiusNorm) {
                        when (state.activeTab) {
                            LayerStudioToolTab.BRUSH -> {
                                val pts = mutableListOf<NormalizedPoint>()
                                detectDragGestures(
                                    onDragStart = { off ->
                                        pts.clear()
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            pts += NormalizedPoint((off.x / canvasSize.width).coerceIn(0f, 1f), (off.y / canvasSize.height).coerceIn(0f, 1f))
                                        }
                                    },
                                    onDrag = { ch, _ ->
                                        ch.consume()
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            pts += NormalizedPoint((ch.position.x / canvasSize.width).coerceIn(0f, 1f), (ch.position.y / canvasSize.height).coerceIn(0f, 1f))
                                        }
                                    },
                                    onDragEnd = { viewModel.appendBrushStroke(pts.toList()); pts.clear() }
                                )
                            }
                            LayerStudioToolTab.MASK -> {
                                val pts = mutableListOf<NormalizedPoint>()
                                detectDragGestures(
                                    onDragStart = { off ->
                                        pts.clear()
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            pts += NormalizedPoint((off.x / canvasSize.width).coerceIn(0f, 1f), (off.y / canvasSize.height).coerceIn(0f, 1f))
                                        }
                                    },
                                    onDrag = { ch, _ ->
                                        ch.consume()
                                        if (canvasSize.width > 0 && canvasSize.height > 0) {
                                            pts += NormalizedPoint((ch.position.x / canvasSize.width).coerceIn(0f, 1f), (ch.position.y / canvasSize.height).coerceIn(0f, 1f))
                                        }
                                    },
                                    onDragEnd = { viewModel.paintLayerMaskStroke(pts.toList()); pts.clear() }
                                )
                            }
                            else -> detectTransformGestures { _, pan, zoom, rot ->
                                if (canvasSize.width > 0 && canvasSize.height > 0) {
                                    viewModel.applyTransformToSelectedLayer(pan.x / canvasSize.width, pan.y / canvasSize.height, zoom, rot)
                                }
                            }
                        }
                    }
            ) {
                TransparencyCheckerboard(Modifier.fillMaxSize())
                if (bmp != null && !bmp.isRecycled) {
                    Image(bmp.asImageBitmap(), stringResource(R.string.layer_studio_canvas_cd), contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
                if (state.snapVerticalGuideX != null || state.snapHorizontalGuideY != null) {
                    Canvas(Modifier.fillMaxSize()) {
                        val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        state.snapVerticalGuideX?.let { gx -> drawLine(Color(0xFF29B6F6), Offset(size.width * gx, 0f), Offset(size.width * gx, size.height), 2.5f, pathEffect = dash) }
                        state.snapHorizontalGuideY?.let { gy -> drawLine(Color(0xFF29B6F6), Offset(0f, size.height * gy), Offset(size.width, size.height * gy), 2.5f, pathEffect = dash) }
                    }
                }
                if (state.showHistogram && state.showClippingZebra) ClippingZebraCanvasOverlay(histogramWorkspace, histogramGen, Modifier.fillMaxSize())
                if (state.showHistogram) {
                    LiveHistogramOverlayCard(histogramWorkspace, histogramGen, state.showClippingZebra, viewModel::toggleClippingZebra, Modifier.align(Alignment.BottomEnd).padding(8.dp).fillMaxWidth(0.7f))
                }
            }

            if (state.isExporting) LinearProgressIndicator(progress = { (state.exportPercent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LayerStudioToolTab.entries.forEach { tab ->
                    FilterChip(selected = state.activeTab == tab, onClick = { viewModel.setActiveTab(tab) }, label = { Text(stringResource(tab.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }

            when (state.activeTab) {
                LayerStudioToolTab.LAYERS -> LayerStackPanel(
                    state, viewModel,
                    onPickOverlayPhoto = { overlayPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onPickCutoutLayer = { cutoutDocPicker.launch(MediaFormatRegistry.PHOTO_PICKER_MIME_TYPES) },
                    onOpenAiCutout = onOpenAiCutout?.let { fn -> { fn(state.project?.basePhotoUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)) } }
                )
                LayerStudioToolTab.MASK -> LayerMaskBrushPanel(state, viewModel)
                LayerStudioToolTab.ADJUST -> LayerAdjustPanel(state, viewModel) { lutPicker.launch(arrayOf("*/*")) }
                LayerStudioToolTab.BRUSH -> LayerBrushPanel(state, viewModel)
                LayerStudioToolTab.TEXT_SHAPE -> LayerTextAndShapePanel(state, viewModel) { fontPicker.launch(arrayOf("*/*")) }
                LayerStudioToolTab.EXPORT -> LayerExportPanel(state, viewModel, onSmartShare?.let { share -> { viewModel.renderSmartShareTemp { share(listOf(it)) } } })
            }

            state.exportStatus?.let { msg ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(msg.asString(), modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
            state.errorMessage?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(err.asString(), modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
    }
}

@Composable
private fun TransparencyCheckerboard(modifier: Modifier = Modifier) {
    Canvas(modifier.background(Color(0xFF202024))) {
        val cell = 24f
        val cols = (size.width / cell).toInt() + 1
        val rows = (size.height / cell).toInt() + 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if ((r + c) % 2 == 0) {
                    drawRect(Color(0xFF2E2E34), topLeft = Offset(c * cell, r * cell), size = Size(cell, cell))
                }
            }
        }
    }
}
