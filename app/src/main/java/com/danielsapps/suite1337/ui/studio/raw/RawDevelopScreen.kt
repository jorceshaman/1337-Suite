package com.danielsapps.suite1337.ui.studio.raw

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.height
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
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.danielsapps.suite1337.core.studio.raw.RawTileMathProcessor
import com.danielsapps.suite1337.core.studio.raw.RawToneCurvePreset
import com.danielsapps.suite1337.core.studio.raw.RawWhiteBalanceMode
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.LutGradingStripCard
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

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
            val ok = withContext(Dispatchers.Default) {
                LiveHistogramAnalyzer.analyzeBitmap(activeBitmap, histogramWorkspace)
            }
            if (ok) histogramGen = histogramWorkspace.generation
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.loadSource(uri) }

    val lutPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) viewModel.importLut(uri) }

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
                            Icon(
                                Icons.Default.RestartAlt,
                                contentDescription = stringResource(R.string.raw_reset_all_btn)
                            )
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
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            Icons.Default.RawOn,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = stringResource(R.string.raw_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.raw_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = { sourcePicker.launch(arrayOf("image/*", "application/octet-stream", "*/*")) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.raw_pick_btn))
                        }
                    }
                }
                return@Column
            }

            if (state.isLoadingSource) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(R.string.raw_status_decoding),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            state.sourceMeta?.let { meta ->
                // File + EXIF + Bit-Depth header
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = meta.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = meta.exifBadge ?: "${meta.width}x${meta.height}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (meta.is16BitRaw) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                }
                            ) {
                                Text(
                                    text = stringResource(
                                        if (meta.is16BitRaw) R.string.raw_badge_16bit else R.string.raw_badge_standard
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedButton(
                                onClick = { sourcePicker.launch(arrayOf("image/*", "application/octet-stream", "*/*")) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.raw_change_file_btn))
                            }
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = if (state.isComparingOriginal) {
                                    MaterialTheme.colorScheme.tertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .pointerInput(Unit) {
                                        detectTapGestures(
                                            onPress = {
                                                viewModel.setComparingOriginal(true)
                                                try {
                                                    tryAwaitRelease()
                                                } finally {
                                                    viewModel.setComparingOriginal(false)
                                                }
                                            }
                                        )
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Icon(Icons.Default.Compare, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = stringResource(
                                            if (state.isComparingOriginal) {
                                                R.string.raw_compare_showing_original
                                            } else {
                                                R.string.raw_compare_hold_btn
                                            }
                                        ),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                            }
                        }
                    }
                }

                // Live Developed Preview + Clipping Zebra + Histogram Overlay
                if (activeBitmap != null && !activeBitmap.isRecycled) {
                    val aspect = (activeBitmap.width.toFloat() / activeBitmap.height.coerceAtLeast(1).toFloat())
                        .coerceIn(0.55f, 2.0f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF141414))
                    ) {
                        Image(
                            bitmap = activeBitmap.asImageBitmap(),
                            contentDescription = meta.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (state.showHistogram && state.showClippingZebra) {
                            ClippingZebraCanvasOverlay(
                                workspace = histogramWorkspace,
                                generation = histogramGen,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        if (state.showHistogram) {
                            LiveHistogramOverlayCard(
                                workspace = histogramWorkspace,
                                generation = histogramGen,
                                showClippingZebra = state.showClippingZebra,
                                onToggleClippingZebra = viewModel::toggleClippingZebra,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp)
                                    .fillMaxWidth(0.76f)
                            )
                        }
                        if (state.isComparingOriginal) {
                            Surface(
                                color = Color.Black.copy(alpha = 0.72f),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .padding(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.raw_compare_showing_original),
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                // 4-Tab Bar
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RawDevelopTab.entries.forEach { tab ->
                        FilterChip(
                            selected = state.activeTab == tab,
                            onClick = { viewModel.setActiveTab(tab) },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (tab) {
                                        RawDevelopTab.LIGHT_WB -> Icons.Default.Tune
                                        RawDevelopTab.TONE_CURVE -> Icons.Default.ShowChart
                                        RawDevelopTab.COLOR_LUT -> Icons.Default.Palette
                                        RawDevelopTab.EXPORT -> Icons.Default.SaveAlt
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            label = { Text(stringResource(tab.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                // Tab Panels
                val p = state.params
                when (state.activeTab) {
                    RawDevelopTab.LIGHT_WB -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                RawSliderRow(
                                    label = stringResource(R.string.raw_exposure_label, formatSigned(p.exposureEv, "%.2f")),
                                    value = p.exposureEv,
                                    valueRange = -4f..4f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(exposureEv = v) } }
                                )

                                StudioDropdown(
                                    label = stringResource(R.string.raw_wb_mode_label),
                                    options = RawWhiteBalanceMode.entries.map { mode ->
                                        StudioOption(mode, stringResource(mode.labelRes))
                                    },
                                    selected = p.wbMode,
                                    onSelect = viewModel::setWhiteBalanceMode
                                )

                                RawSliderRow(
                                    label = stringResource(R.string.raw_temp_label, p.tempKelvin),
                                    value = p.tempKelvin.toFloat(),
                                    valueRange = 2000f..12000f,
                                    onValueChange = { v ->
                                        viewModel.updateParams {
                                            it.copy(wbMode = RawWhiteBalanceMode.CUSTOM, tempKelvin = v.roundToInt())
                                        }
                                    }
                                )
                                RawSliderRow(
                                    label = stringResource(R.string.raw_tint_label, formatSigned(p.tint, "%.0f")),
                                    value = p.tint,
                                    valueRange = -100f..100f,
                                    onValueChange = { v ->
                                        viewModel.updateParams {
                                            it.copy(wbMode = RawWhiteBalanceMode.CUSTOM, tint = v)
                                        }
                                    }
                                )

                                HorizontalDivider()

                                RawSliderRow(
                                    label = stringResource(R.string.raw_highlight_recovery_label, (p.highlightRecovery * 100f).roundToInt()),
                                    value = p.highlightRecovery,
                                    valueRange = 0f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(highlightRecovery = v) } }
                                )
                                RawSliderRow(
                                    label = stringResource(R.string.raw_shadow_lift_label, formatSigned(p.shadowLift * 100f, "%.0f")),
                                    value = p.shadowLift,
                                    valueRange = -1f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(shadowLift = v) } }
                                )
                                RawSliderRow(
                                    label = stringResource(R.string.raw_contrast_label, formatSigned(p.contrast * 100f, "%.0f")),
                                    value = p.contrast,
                                    valueRange = -1f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(contrast = v) } }
                                )
                                RawSliderRow(
                                    label = stringResource(R.string.raw_blacks_label, formatSigned(p.blacks * 100f, "%.0f")),
                                    value = p.blacks,
                                    valueRange = -1f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(blacks = v) } }
                                )
                                RawSliderRow(
                                    label = stringResource(R.string.raw_whites_label, formatSigned(p.whites * 100f, "%.0f")),
                                    value = p.whites,
                                    valueRange = -1f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(whites = v) } }
                                )
                            }
                        }
                    }

                    RawDevelopTab.TONE_CURVE -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.raw_curve_presets_label),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    RawToneCurvePreset.entries.forEach { preset ->
                                        FilterChip(
                                            selected = p.toneCurveAnchors == preset.anchors,
                                            onClick = { viewModel.setToneCurvePreset(preset) },
                                            label = { Text(stringResource(preset.labelRes)) },
                                            modifier = Modifier.heightIn(min = 48.dp)
                                        )
                                    }
                                }

                                ToneCurvePreviewCanvas(
                                    anchors = p.toneCurveAnchors,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(172.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFF141414))
                                )

                                val pointLabels = listOf(
                                    R.string.raw_curve_black_pt,
                                    R.string.raw_curve_shadow_pt,
                                    R.string.raw_curve_mid_pt,
                                    R.string.raw_curve_high_pt,
                                    R.string.raw_curve_white_pt
                                )
                                pointLabels.forEachIndexed { idx, lblRes ->
                                    val v = p.toneCurveAnchors.getOrElse(idx) { idx * 0.25f }
                                    RawSliderRow(
                                        label = stringResource(lblRes, (v * 100f).roundToInt()),
                                        value = v,
                                        valueRange = 0f..1f,
                                        onValueChange = { next -> viewModel.setToneCurveAnchor(idx, next) }
                                    )
                                }
                            }
                        }
                    }

                    RawDevelopTab.COLOR_LUT -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                RawSliderRow(
                                    label = stringResource(R.string.raw_vibrance_label, formatSigned(p.vibrance * 100f, "%.0f")),
                                    value = p.vibrance,
                                    valueRange = -1f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(vibrance = v) } }
                                )
                                RawSliderRow(
                                    label = stringResource(R.string.raw_saturation_label, formatSigned(p.saturation * 100f, "%.0f")),
                                    value = p.saturation,
                                    valueRange = -1f..1f,
                                    onValueChange = { v -> viewModel.updateParams { it.copy(saturation = v) } }
                                )
                            }
                        }

                        LutGradingStripCard(
                            luts = state.availableLuts,
                            swatches = state.lutSwatches,
                            selectedLutPath = p.lutFilePath,
                            intensity = p.lutIntensity,
                            onImportLutClick = { lutPicker.launch(arrayOf("*/*")) },
                            onSelectLut = { path -> viewModel.updateParams { it.copy(lutFilePath = path) } },
                            onIntensityChange = { alpha -> viewModel.updateParams { it.copy(lutIntensity = alpha) } },
                            onDeleteLut = viewModel::deleteLut
                        )
                    }

                    RawDevelopTab.EXPORT -> {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                StudioDropdown(
                                    label = stringResource(R.string.raw_export_format_label),
                                    options = RawExportFormat.entries.map { fmt ->
                                        StudioOption(fmt, stringResource(fmt.labelRes))
                                    },
                                    selected = state.exportFormat,
                                    onSelect = viewModel::setExportFormat
                                )
                                if (state.exportFormat.supportsQuality) {
                                    RawSliderRow(
                                        label = stringResource(R.string.raw_export_quality_label, state.exportQuality),
                                        value = state.exportQuality.toFloat(),
                                        valueRange = 40f..100f,
                                        onValueChange = { viewModel.setExportQuality(it.roundToInt()) }
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            text = stringResource(R.string.raw_preserve_exif_title),
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = stringResource(R.string.raw_preserve_exif_sub),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    SuiteSwitch(
                                        checked = p.preserveExif,
                                        onCheckedChange = viewModel::setPreserveExif
                                    )
                                }

                                HorizontalDivider()

                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = viewModel::developAndSave,
                                        enabled = !state.isExporting,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.SaveAlt, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.raw_develop_save_btn))
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.queueInActivityHub {
                                                scope.launch {
                                                    snackbarHostState.showSnackbar(resources.getString(R.string.raw_queued_snack))
                                                }
                                                onOpenQueue?.invoke()
                                            }
                                        },
                                        enabled = !state.isExporting,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.raw_queue_btn))
                                    }
                                }

                                if (onOpenLayerEditor != null || onOpenMaskingCanvas != null) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (onOpenLayerEditor != null) {
                                            OutlinedButton(
                                                onClick = { viewModel.renderHandoffForEditor(onOpenLayerEditor) },
                                                enabled = !state.isExporting,
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Icon(Icons.Default.Layers, contentDescription = null)
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(stringResource(R.string.raw_handoff_layer_btn))
                                            }
                                        }
                                        if (onOpenMaskingCanvas != null) {
                                            OutlinedButton(
                                                onClick = { viewModel.renderHandoffForEditor(onOpenMaskingCanvas) },
                                                enabled = !state.isExporting,
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) {
                                                Icon(Icons.Default.Brush, contentDescription = null)
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(stringResource(R.string.raw_handoff_mask_btn))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.isExporting) {
                LinearProgressIndicator(
                    progress = { (state.exportPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            state.statusMessage?.let { msg ->
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (state.lastExportUri != null) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Text(
                                text = msg.asString(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                        state.lastExportUri?.let { outUri ->
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        runCatching {
                                            val mime = context.contentResolver.getType(outUri) ?: "image/*"
                                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                                setDataAndType(outUri, mime)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(viewIntent)
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.raw_open_export_btn))
                                }
                                if (onInspectOutput != null) {
                                    OutlinedButton(
                                        onClick = { onInspectOutput(outUri) },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.Info, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(stringResource(R.string.raw_inspect_export_btn))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            state.errorMessage?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err.asString(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RawSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium
        )
        SuiteSlider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange
        )
    }
}

@Composable
private fun ToneCurvePreviewCanvas(
    anchors: List<Float>,
    modifier: Modifier = Modifier
) {
    val curveLut = remember(anchors) {
        RawTileMathProcessor.buildMonotoneCubicToneCurveLut(anchors, FloatArray(129))
    }
    val curvePath = remember { Path() }
    val primaryColor = MaterialTheme.colorScheme.primary
    Canvas(modifier = modifier.padding(10.dp)) {
        val w = size.width
        val h = size.height
        val grid = Color.White.copy(alpha = 0.16f)
        for (i in 1..3) {
            val f = i * 0.25f
            drawLine(grid, Offset(w * f, 0f), Offset(w * f, h), strokeWidth = 1f)
            drawLine(grid, Offset(0f, h * f), Offset(w, h * f), strokeWidth = 1f)
        }
        // Diagonal identity reference
        drawLine(Color.White.copy(alpha = 0.30f), Offset(0f, h), Offset(w, 0f), strokeWidth = 1.5f)

        curvePath.rewind()
        val last = curveLut.lastIndex.coerceAtLeast(1)
        curvePath.moveTo(0f, h * (1f - curveLut[0].coerceIn(0f, 1f)))
        for (i in 1..last) {
            val x = (i.toFloat() / last.toFloat()) * w
            val y = h * (1f - curveLut[i].coerceIn(0f, 1f))
            curvePath.lineTo(x, y)
        }
        drawPath(curvePath, color = primaryColor, style = Stroke(width = 4f))

        anchors.forEachIndexed { idx, yVal ->
            val ax = (idx / 4f) * w
            val ay = (1f - yVal.coerceIn(0f, 1f)) * h
            drawCircle(color = Color.White, radius = 7f, center = Offset(ax, ay))
            drawCircle(color = primaryColor, radius = 4f, center = Offset(ax, ay))
        }
    }
}

private fun formatSigned(value: Float, format: String): String {
    val formatted = String.format(Locale.US, format, value)
    return if (value > 0f && !formatted.startsWith("+")) "+$formatted" else formatted
}
