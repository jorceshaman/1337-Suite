package com.danielsapps.suite1337.ui.studio.raw

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RawOn
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.core.studio.raw.RawExportFormat
import com.danielsapps.suite1337.core.studio.raw.RawWhiteBalanceMode
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RawDevelopScreen(
    viewModel: RawDevelopViewModel,
    initialUri: Uri? = null,
    queueBadgeSlot: (@Composable () -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    onOpenLayerEditor: ((Uri) -> Unit)? = null,
    onOpenMaskingCanvas: ((Uri) -> Unit)? = null,
    onInspectOutput: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val histogramWorkspace = remember { HistogramWorkspace() }
    var histogramGen by remember { mutableLongStateOf(0L) }

    LaunchedEffect(initialUri) {
        if (initialUri != null && state.sourceMeta?.uri != initialUri) {
            viewModel.loadSource(initialUri)
        }
    }

    val activeBitmap = if (state.isComparingOriginal) state.originalBitmap else (state.previewBitmap ?: state.originalBitmap)
    LaunchedEffect(activeBitmap, state.showHistogram) {
        if (state.showHistogram && activeBitmap != null && !activeBitmap.isRecycled) {
            val ok = withContext(Dispatchers.Default) { LiveHistogramAnalyzer.analyzeBitmap(activeBitmap, histogramWorkspace) }
            if (ok) histogramGen = histogramWorkspace.generation
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::loadSource) }
    val lutPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::importLut) }
    val xmpPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(viewModel::importXmpPreset) }
    val batchPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.batchApplyToPhotos(uris) { onOpenQueue?.invoke() }
    }

    Scaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.raw_screen_title),
                onBack = onBack,
                actions = {
                    if (state.sourceMeta != null) {
                        IconButton(onClick = viewModel::toggleHistogram) {
                            Icon(
                                Icons.Default.BarChart,
                                contentDescription = stringResource(R.string.hist_toggle_cd),
                                tint = if (state.showHistogram) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(onClick = viewModel::resetAll) {
                            Icon(Icons.Default.RestartAlt, contentDescription = stringResource(R.string.raw_reset_all_btn))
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
            if (state.sourceMeta == null && !state.isLoadingSource) {
                EmptyRawSourceCard { sourcePicker.launch(arrayOf("image/*", "application/octet-stream", "*/*")) }
                return@Column
            }

            if (state.isLoadingSource) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.raw_status_decoding), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            state.sourceMeta?.let { meta ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(meta.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(meta.exifBadge ?: "${meta.width}x${meta.height}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (meta.is16BitRaw) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    stringResource(if (meta.is16BitRaw) R.string.raw_badge_16bit else R.string.raw_badge_standard),
                                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(onClick = { sourcePicker.launch(arrayOf("image/*", "application/octet-stream", "*/*")) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(Icons.Default.FolderOpen, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.raw_change_file_btn))
                            }
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = if (state.isComparingOriginal) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.heightIn(min = 48.dp).pointerInput(Unit) {
                                    detectTapGestures(onPress = {
                                        viewModel.setComparingOriginal(true)
                                        try { tryAwaitRelease() } finally { viewModel.setComparingOriginal(false) }
                                    })
                                }
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                    Icon(Icons.Default.Compare, null, Modifier.size(18.dp))
                                    Text(stringResource(if (state.isComparingOriginal) R.string.raw_compare_showing_original else R.string.raw_compare_hold_btn), style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }

                if (activeBitmap != null && !activeBitmap.isRecycled) {
                    val aspect = (activeBitmap.width.toFloat() / activeBitmap.height.coerceAtLeast(1)).coerceIn(0.55f, 2.0f)
                    val interactivePick = state.isPointColorEyedropperActive || state.isTapSelectMaskActive
                    val defaultMaskName = stringResource(R.string.lr_mask_default_name, state.params.grading.localMasks.size + 1)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF141414))
                            .pointerInput(interactivePick) {
                                if (interactivePick) {
                                    detectTapGestures { offset ->
                                        viewModel.onPreviewCanvasTap(
                                            normX = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                            normY = (offset.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f),
                                            defaultMaskName = defaultMaskName
                                        )
                                    }
                                }
                            }
                    ) {
                        Image(activeBitmap.asImageBitmap(), meta.displayName, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        if (state.showHistogram && state.showClippingZebra) {
                            ClippingZebraCanvasOverlay(histogramWorkspace, histogramGen, Modifier.fillMaxSize())
                        }
                        if (state.showHistogram) {
                            LiveHistogramOverlayCard(
                                histogramWorkspace, histogramGen, state.showClippingZebra, viewModel::toggleClippingZebra,
                                Modifier.align(Alignment.BottomEnd).padding(8.dp).fillMaxWidth(0.76f)
                            )
                        }
                        if (interactivePick) {
                            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.9f), shape = RoundedCornerShape(8.dp), modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                                Text(
                                    stringResource(if (state.isPointColorEyedropperActive) R.string.lr_point_color_tap_hint else R.string.lr_mask_tap_hint),
                                    style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    RawDevelopTab.entries.forEach { tab ->
                        FilterChip(
                            selected = state.activeTab == tab,
                            onClick = { viewModel.setActiveTab(tab) },
                            leadingIcon = {
                                Icon(
                                    when (tab) {
                                        RawDevelopTab.LIGHT_WB -> Icons.Default.Tune
                                        RawDevelopTab.CURVES_OPTICS -> Icons.Default.ShowChart
                                        RawDevelopTab.HSL_WHEELS -> Icons.Default.Palette
                                        RawDevelopTab.MASKING -> Icons.Default.AutoAwesome
                                        RawDevelopTab.EXPORT -> Icons.Default.SaveAlt
                                    },
                                    null, Modifier.size(18.dp)
                                )
                            },
                            label = { Text(stringResource(tab.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                val p = state.params
                when (state.activeTab) {
                    RawDevelopTab.LIGHT_WB -> Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            RawLabeledSlider(stringResource(R.string.raw_exposure_label, formatSigned(p.exposureEv, "%.2f")), p.exposureEv, -4f..4f) { v -> viewModel.updateParams { it.copy(exposureEv = v) } }
                            StudioDropdown(stringResource(R.string.raw_wb_mode_label), RawWhiteBalanceMode.entries.map { StudioOption(it, stringResource(it.labelRes)) }, p.wbMode, viewModel::setWhiteBalanceMode)
                            RawLabeledSlider(stringResource(R.string.raw_temp_label, p.tempKelvin), p.tempKelvin.toFloat(), 2000f..12000f) { v -> viewModel.updateParams { it.copy(wbMode = RawWhiteBalanceMode.CUSTOM, tempKelvin = v.roundToInt()) } }
                            RawLabeledSlider(stringResource(R.string.raw_tint_label, formatSigned(p.tint, "%.0f")), p.tint, -100f..100f) { v -> viewModel.updateParams { it.copy(wbMode = RawWhiteBalanceMode.CUSTOM, tint = v) } }
                            HorizontalDivider()
                            RawLabeledSlider(stringResource(R.string.raw_highlight_recovery_label, (p.highlightRecovery * 100f).roundToInt()), p.highlightRecovery, 0f..1f) { v -> viewModel.updateParams { it.copy(highlightRecovery = v) } }
                            RawLabeledSlider(stringResource(R.string.raw_shadow_lift_label, formatSigned(p.shadowLift * 100f, "%.0f")), p.shadowLift, -1f..1f) { v -> viewModel.updateParams { it.copy(shadowLift = v) } }
                            RawLabeledSlider(stringResource(R.string.raw_contrast_label, formatSigned(p.contrast * 100f, "%.0f")), p.contrast, -1f..1f) { v -> viewModel.updateParams { it.copy(contrast = v) } }
                            RawLabeledSlider(stringResource(R.string.raw_blacks_label, formatSigned(p.blacks * 100f, "%.0f")), p.blacks, -1f..1f) { v -> viewModel.updateParams { it.copy(blacks = v) } }
                            RawLabeledSlider(stringResource(R.string.raw_whites_label, formatSigned(p.whites * 100f, "%.0f")), p.whites, -1f..1f) { v -> viewModel.updateParams { it.copy(whites = v) } }
                        }
                    }
                    RawDevelopTab.CURVES_OPTICS -> RawCurvesAndOpticsPanel(state, viewModel)
                    RawDevelopTab.HSL_WHEELS -> RawHslAndWheelsPanel(state, viewModel, { lutPicker.launch(arrayOf("*/*")) }, viewModel::deleteLut)
                    RawDevelopTab.MASKING -> RawDevelopMaskingPanel(state, viewModel, { xmpPicker.launch(arrayOf("*/*")) }, { batchPicker.launch(arrayOf("image/*", "*/*")) })
                    RawDevelopTab.EXPORT -> RawExportPanel(state, viewModel, onOpenQueue, onOpenLayerEditor, onOpenMaskingCanvas) {
                        scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.raw_queued_snack)) }
                    }
                }
            }

            if (state.isExporting) LinearProgressIndicator(progress = { (state.exportPercent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())

            state.statusMessage?.let { msg ->
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (state.lastExportUri != null) Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary)
                            Text(msg.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                        state.lastExportUri?.let { outUri ->
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(outUri, context.contentResolver.getType(outUri) ?: "image/*")
                                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        })
                                    }
                                }, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null); Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.raw_open_export_btn))
                                }
                                if (onInspectOutput != null) {
                                    OutlinedButton(onClick = { onInspectOutput(outUri) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Icon(Icons.Default.Info, null); Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.raw_inspect_export_btn))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            state.errorMessage?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(err.asString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(12.dp))
                }
            }
        }
    }
}

@Composable
private fun EmptyRawSourceCard(onPick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.RawOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
            Text(stringResource(R.string.raw_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.raw_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onPick, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.raw_pick_btn))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RawExportPanel(
    state: RawDevelopUiState,
    viewModel: RawDevelopViewModel,
    onOpenQueue: (() -> Unit)?,
    onOpenLayerEditor: ((Uri) -> Unit)?,
    onOpenMaskingCanvas: ((Uri) -> Unit)?,
    onQueuedSnack: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioDropdown(stringResource(R.string.raw_export_format_label), RawExportFormat.entries.map { StudioOption(it, stringResource(it.labelRes)) }, state.exportFormat, viewModel::setExportFormat)
            if (state.exportFormat.supportsQuality) {
                RawLabeledSlider(stringResource(R.string.raw_export_quality_label, state.exportQuality), state.exportQuality.toFloat(), 40f..100f) { viewModel.setExportQuality(it.roundToInt()) }
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(stringResource(R.string.raw_preserve_exif_title), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(stringResource(R.string.raw_preserve_exif_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SuiteSwitch(checked = state.params.preserveExif, onCheckedChange = viewModel::setPreserveExif)
            }
            HorizontalDivider()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::developAndSave, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.SaveAlt, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.raw_develop_save_btn))
                }
                OutlinedButton(onClick = { viewModel.queueInActivityHub { onQueuedSnack(); onOpenQueue?.invoke() } }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.raw_queue_btn))
                }
            }
            if (onOpenLayerEditor != null || onOpenMaskingCanvas != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onOpenLayerEditor != null) {
                        OutlinedButton(onClick = { viewModel.renderHandoffForEditor(onOpenLayerEditor) }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Layers, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.raw_handoff_layer_btn))
                        }
                    }
                    if (onOpenMaskingCanvas != null) {
                        OutlinedButton(onClick = { viewModel.renderHandoffForEditor(onOpenMaskingCanvas) }, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.Brush, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.raw_handoff_mask_btn))
                        }
                    }
                }
            }
        }
    }
}

private fun formatSigned(value: Float, format: String): String {
    val formatted = String.format(Locale.US, format, value)
    return if (value > 0f && !formatted.startsWith("+")) "+$formatted" else formatted
}
