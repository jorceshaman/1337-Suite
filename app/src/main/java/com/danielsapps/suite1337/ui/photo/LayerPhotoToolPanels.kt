package com.danielsapps.suite1337.ui.photo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.photo.BrushToolType
import com.danielsapps.suite1337.core.media.photo.ColorAdjustments
import com.danielsapps.suite1337.core.media.photo.PhotoFilterPreset
import com.danielsapps.suite1337.core.media.photo.StudioFontStyle
import com.danielsapps.suite1337.core.media.photo.StudioLayer
import com.danielsapps.suite1337.core.media.photo.StudioShapeType
import com.danielsapps.suite1337.ui.components.LutGradingStripCard
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import kotlin.math.roundToInt

private val SWATCH_COLORS = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFFF3B30.toInt(),
    0xFFFF9500.toInt(), 0xFFFFD60A.toInt(), 0xFF30D158.toInt(),
    0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt()
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerAdjustPanel(
    state: LayerPhotoEditorUiState,
    viewModel: LayerPhotoEditorViewModel,
    onImportLutClick: () -> Unit
) {
    val activeAdj = (state.selectedLayer as? StudioLayer.AdjustmentLayer)?.adjustments
        ?: state.project?.baseLayer?.adjustments
        ?: ColorAdjustments()
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.layer_studio_tab_adjust), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                AssistChip(onClick = viewModel::resetAdjustments, label = { Text(stringResource(R.string.raw_reset_all_btn)) }, modifier = Modifier.heightIn(min = 48.dp))
            }
            StudioDropdown(
                label = stringResource(R.string.layer_studio_filters_heading),
                options = PhotoFilterPreset.entries.map { StudioOption(it, stringResource(it.labelRes)) },
                selected = activeAdj.filterPreset,
                onSelect = { preset -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(filterPreset = preset) } }
            )
            AdjSlider(stringResource(R.string.layer_studio_adj_exposure), activeAdj.exposure) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(exposure = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_brightness), activeAdj.brightness) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(brightness = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_contrast), activeAdj.contrast) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(contrast = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_saturation), activeAdj.saturation) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(saturation = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_warmth), activeAdj.warmth) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(warmth = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_highlights), activeAdj.highlights) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(highlights = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_shadows), activeAdj.shadows) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(shadows = v) } }
            AdjSlider(stringResource(R.string.layer_studio_adj_vignette), activeAdj.vignette, 0f..1f) { v -> viewModel.updateAdjustmentsOnActiveOrBase { it.copy(vignette = v) } }
        }
    }
    LutGradingStripCard(
        luts = state.availableLuts, swatches = state.lutSwatches,
        selectedLutPath = activeAdj.lutFilePath, intensity = activeAdj.lutIntensity,
        onImportLutClick = onImportLutClick, onSelectLut = viewModel::setLut,
        onIntensityChange = viewModel::setLutIntensity, onDeleteLut = viewModel::deleteLut
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerBrushPanel(state: LayerPhotoEditorUiState, viewModel: LayerPhotoEditorViewModel) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.layer_studio_tab_brush), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                AssistChip(onClick = viewModel::addBrushLayer, label = { Text(stringResource(R.string.layer_add_brush)) }, modifier = Modifier.heightIn(min = 48.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BrushToolType.entries.forEach { t ->
                    FilterChip(selected = state.activeBrushTool == t, onClick = { viewModel.setBrushTool(t) }, label = { Text(stringResource(t.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            ColorSwatchRow(state.brushColorArgb, viewModel::setBrushColor)
            AdjSlider(stringResource(R.string.layer_studio_brush_size, (state.brushWidthFraction * 100f).roundToInt()), state.brushWidthFraction, 0.005f..0.12f, viewModel::setBrushWidth)
            AdjSlider(stringResource(R.string.layer_studio_brush_softness, (state.brushSoftness * 100f).roundToInt()), state.brushSoftness, 0f..1f, viewModel::setBrushSoftness)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerTextAndShapePanel(
    state: LayerPhotoEditorUiState,
    viewModel: LayerPhotoEditorViewModel,
    onPickCustomFont: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = viewModel::addTextLayer, leadingIcon = { Icon(Icons.Default.TextFields, null, Modifier.size(16.dp)) }, label = { Text(stringResource(R.string.layer_add_text)) }, modifier = Modifier.heightIn(min = 48.dp))
                StudioShapeType.entries.forEach { sh ->
                    AssistChip(onClick = { viewModel.addShapeLayer(sh) }, label = { Text(stringResource(sh.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            when (val sel = state.selectedLayer) {
                is StudioLayer.TextOverlay -> {
                    HorizontalDivider()
                    OutlinedTextField(
                        value = sel.text,
                        onValueChange = { txt -> viewModel.updateLayer(sel.id, false) { if (it is StudioLayer.TextOverlay) it.copy(text = txt) else it } },
                        label = { Text(stringResource(R.string.layer_studio_text_content)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StudioFontStyle.entries.forEach { fs ->
                            FilterChip(selected = sel.fontStyle == fs && sel.customFontPath == null, onClick = { viewModel.updateLayer(sel.id) { if (it is StudioLayer.TextOverlay) it.copy(fontStyle = fs, customFontPath = null, customFontName = null) else it } }, label = { Text(stringResource(fs.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                        OutlinedButton(onClick = onPickCustomFont, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(Icons.Default.FontDownload, null, Modifier.size(16.dp))
                            Text(" " + (sel.customFontName ?: stringResource(R.string.layer_import_font_btn)))
                        }
                    }
                    ColorSwatchRow(sel.colorArgb) { c -> viewModel.updateLayer(sel.id) { if (it is StudioLayer.TextOverlay) it.copy(colorArgb = c) else it } }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.layer_studio_drop_shadow))
                        SuiteSwitch(checked = sel.hasShadow, onCheckedChange = { sh -> viewModel.updateLayer(sel.id) { if (it is StudioLayer.TextOverlay) it.copy(hasShadow = sh) else it } })
                    }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.layer_text_pill_toggle))
                        SuiteSwitch(checked = sel.pillBackgroundEnabled, onCheckedChange = { p -> viewModel.updateLayer(sel.id) { if (it is StudioLayer.TextOverlay) it.copy(pillBackgroundEnabled = p) else it } })
                    }
                    if (sel.pillBackgroundEnabled) {
                        ColorSwatchRow(sel.pillColorArgb) { c -> viewModel.updateLayer(sel.id) { if (it is StudioLayer.TextOverlay) it.copy(pillColorArgb = (c and 0x00FFFFFF) or (0xCC shl 24)) else it } }
                    }
                }
                is StudioLayer.ShapeSticker -> {
                    HorizontalDivider()
                    ColorSwatchRow(sel.fillColorArgb) { c -> viewModel.updateLayer(sel.id) { if (it is StudioLayer.ShapeSticker) it.copy(fillColorArgb = c) else it } }
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.layer_studio_shape_filled))
                        SuiteSwitch(checked = sel.filled, onCheckedChange = { f -> viewModel.updateLayer(sel.id) { if (it is StudioLayer.ShapeSticker) it.copy(filled = f) else it } })
                    }
                }
                else -> Unit
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayerExportPanel(
    state: LayerPhotoEditorUiState,
    viewModel: LayerPhotoEditorViewModel,
    onSmartShareClick: (() -> Unit)?
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            StudioDropdown(
                stringResource(R.string.raw_export_format_label),
                LayerExportKind.entries.map { StudioOption(it, stringResource(it.labelRes)) },
                state.exportKind, viewModel::setExportKind
            )
            if (state.exportKind == LayerExportKind.JPEG || state.exportKind == LayerExportKind.WEBP_LOSSLESS) {
                Text(stringResource(R.string.raw_export_quality_label, state.quality), style = MaterialTheme.typography.labelMedium)
                SuiteSlider(value = state.quality.toFloat(), onValueChange = { viewModel.setQuality(it.roundToInt()) }, valueRange = 40f..100f)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::saveProjectAs1337Layers, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Save, null, Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.layer_save_project_btn))
                }
                Button(onClick = viewModel::exportProjectNow, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.SaveAlt, null, Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.layer_export_now_btn))
                }
                if (onSmartShareClick != null) {
                    OutlinedButton(onClick = onSmartShareClick, enabled = !state.isExporting, modifier = Modifier.heightIn(min = 48.dp)) {
                        Icon(Icons.Default.Share, null, Modifier.size(18.dp))
                        Text(" " + stringResource(R.string.viewer_primary_share))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchRow(selectedArgb: Int, onPick: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SWATCH_COLORS.forEach { argb ->
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(Color(argb))
                    .border(if (selectedArgb == argb) 3.dp else 1.dp, if (selectedArgb == argb) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                    .clickable { onPick(argb) }
            )
        }
    }
}

@Composable
private fun AdjSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float> = -1f..1f, onChange: (Float) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        SuiteSlider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}
