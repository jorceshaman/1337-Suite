package com.danielsapps.suite1337.ui.studio.portrait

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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.portrait.BokehApertureShape
import com.danielsapps.suite1337.core.studio.portrait.ParallaxMotionPreset
import com.danielsapps.suite1337.core.studio.portrait.RedEyeFixMode
import com.danielsapps.suite1337.core.studio.portrait.RelightPreset
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import com.danielsapps.suite1337.ui.studio.StudioDropdown
import com.danielsapps.suite1337.ui.studio.StudioOption
import java.util.Locale

private val LIGHT_SWATCHES = listOf(
    0xFFFFF4E6.toInt() to R.string.portrait_light_color_warm,
    0xFFFFFFFF.toInt() to R.string.portrait_light_color_neutral,
    0xFFBFDFFF.toInt() to R.string.portrait_light_color_cool,
    0xFF00E5FF.toInt() to R.string.portrait_light_color_cyan,
    0xFFFF2EC4.toInt() to R.string.portrait_light_color_magenta,
    0xFFFFB25E.toInt() to R.string.portrait_light_color_gold
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortraitRelightPanel(
    state: PortraitStudioUiState,
    viewModel: PortraitStudioViewModel
) {
    val edit = state.editState
    val activeLight = edit.lights.firstOrNull { it.id == state.selectedLightId } ?: edit.lights.firstOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.portrait_relight_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RelightPreset.entries.forEach { preset ->
                FilterChip(
                    selected = edit.relightPreset == preset,
                    onClick = { viewModel.applyRelightPreset(preset) },
                    label = { Text(stringResource(preset.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            edit.lights.forEachIndexed { idx, light ->
                FilterChip(
                    selected = activeLight?.id == light.id,
                    onClick = { viewModel.selectLight(light.id) },
                    label = { Text(stringResource(R.string.portrait_light_label_fmt, idx + 1)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
            if (edit.lights.size < 4) {
                OutlinedButton(onClick = viewModel::addVirtualLight, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.portrait_light_add))
                }
            }
            if (activeLight != null) {
                OutlinedButton(onClick = viewModel::removeSelectedLight, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" " + stringResource(R.string.portrait_light_remove))
                }
            }
        }

        if (activeLight != null) {
            Text(stringResource(R.string.portrait_light_color_label), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LIGHT_SWATCHES.forEach { (argb, _) ->
                    val selected = activeLight.colorArgb == argb
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (selected) 3.dp else 1.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                shape = CircleShape
                            )
                            .clickable { viewModel.updateSelectedLightColor(argb) }
                    )
                }
            }
            LabeledSlider(stringResource(R.string.portrait_light_depth_z), activeLight.z, 0.15f..1.8f, viewModel::updateSelectedLightDepth)
            LabeledSlider(stringResource(R.string.portrait_light_intensity), activeLight.intensity, 0f..3.0f, viewModel::updateSelectedLightIntensity)
            LabeledSlider(stringResource(R.string.portrait_light_falloff), activeLight.falloff, 0f..4.0f, viewModel::updateSelectedLightFalloff)
        }

        HorizontalDivider()
        LabeledSlider(stringResource(R.string.portrait_light_ambient_fill), edit.ambientFill, 0.05f..1.5f, viewModel::updateAmbientFill)
        LabeledSlider(stringResource(R.string.portrait_light_bg_dim), edit.backgroundDim, 0f..0.95f, viewModel::updateBackgroundDim)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortraitBokehAndParallaxPanel(
    state: PortraitStudioUiState,
    viewModel: PortraitStudioViewModel
) {
    val bokeh = state.editState.bokeh
    val parallax = state.editState.parallax
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.portrait_bokeh_enable), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.portrait_bokeh_focus_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SuiteSwitch(checked = bokeh.enabled, onCheckedChange = viewModel::setBokehEnabled)
        }

        if (bokeh.enabled) {
            LabeledSlider(
                label = "${stringResource(R.string.portrait_bokeh_aperture_label)} · ${stringResource(R.string.portrait_bokeh_fstop_fmt, String.format(Locale.US, "%.1f", bokeh.fStop))}",
                value = bokeh.fStop,
                range = 1.4f..16f,
                onChange = viewModel::setBokehFStop
            )
            LabeledSlider(stringResource(R.string.portrait_bokeh_highlight_bloom), bokeh.highlightBloom, 0f..1f, viewModel::setBokehHighlightBloom)
            LabeledSlider(stringResource(R.string.portrait_bokeh_hair_protection), bokeh.hairProtection, 0f..1f, viewModel::setBokehHairProtection)
            StudioDropdown(
                label = stringResource(R.string.portrait_bokeh_aperture_shape),
                options = BokehApertureShape.entries.map { StudioOption(it, stringResource(it.labelRes)) },
                selected = bokeh.apertureShape,
                onSelect = viewModel::setBokehShape
            )
        }

        HorizontalDivider()
        Text(stringResource(R.string.portrait_parallax_heading), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        StudioDropdown(
            label = stringResource(R.string.portrait_parallax_motion_label),
            options = ParallaxMotionPreset.entries.map { StudioOption(it, stringResource(it.labelRes)) },
            selected = parallax.motionPreset,
            onSelect = viewModel::setParallaxMotion
        )
        LabeledSlider(
            label = stringResource(R.string.portrait_parallax_duration_fmt, String.format(Locale.US, "%.1f", parallax.durationSec)),
            value = parallax.durationSec,
            range = 1.5f..6.0f,
            onChange = viewModel::setParallaxDuration
        )
        Button(
            onClick = viewModel::exportParallaxClip,
            enabled = !state.isExporting && state.sourceBitmap != null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        ) {
            Icon(Icons.Default.MovieCreation, contentDescription = null)
            Text(" " + stringResource(R.string.portrait_action_export_parallax))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PortraitRetouchPanel(
    state: PortraitStudioUiState,
    viewModel: PortraitStudioViewModel,
    onOpenGfpganModels: (() -> Unit)?
) {
    val r = state.editState.retouch
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Touch tools row
        Text(stringResource(R.string.portrait_retouch_tool_mode), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = state.retouchTouchTool == RetouchTouchTool.NONE,
                onClick = { viewModel.setRetouchTouchTool(RetouchTouchTool.NONE) },
                label = { Text(stringResource(R.string.portrait_retouch_tool_none)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = state.retouchTouchTool == RetouchTouchTool.BLEMISH,
                onClick = { viewModel.setRetouchTouchTool(RetouchTouchTool.BLEMISH) },
                label = { Text(stringResource(R.string.portrait_retouch_tool_blemish)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = state.retouchTouchTool == RetouchTouchTool.LIQUIFY,
                onClick = { viewModel.setRetouchTouchTool(RetouchTouchTool.LIQUIFY) },
                label = { Text(stringResource(R.string.portrait_retouch_tool_liquify)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = state.retouchTouchTool == RetouchTouchTool.FREEZE,
                onClick = { viewModel.setRetouchTouchTool(RetouchTouchTool.FREEZE) },
                label = { Text(stringResource(R.string.portrait_retouch_tool_freeze)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
        if (r.blemishTaps.isNotEmpty() || r.liquifyStrokes.isNotEmpty() || r.freezeMaskStrokes.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (r.blemishTaps.isNotEmpty()) {
                    OutlinedButton(onClick = viewModel::clearBlemishTaps, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.portrait_retouch_clear_taps) + " (${r.blemishTaps.size})")
                    }
                }
                if (r.liquifyStrokes.isNotEmpty() || r.freezeMaskStrokes.isNotEmpty()) {
                    OutlinedButton(onClick = viewModel::clearWarpAndFreeze, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.portrait_retouch_clear_warp))
                    }
                }
            }
        }

        // Skin, Eyes, Teeth & Sculpt sliders
        LabeledSlider(stringResource(R.string.portrait_retouch_skin_smooth), r.skinSmoothing, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(skinSmoothing = v) }
        }
        LabeledSlider(stringResource(R.string.portrait_retouch_shine_control), r.shineControl, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(shineControl = v) }
        }
        LabeledSlider(stringResource(R.string.portrait_retouch_under_eye), r.underEyeBrighten, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(underEyeBrighten = v) }
        }
        LabeledSlider(stringResource(R.string.portrait_retouch_catchlight), r.eyeCatchlight, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(eyeCatchlight = v) }
        }
        LabeledSlider(stringResource(R.string.portrait_retouch_iris_clarity), r.irisClarity, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(irisClarity = v) }
        }
        StudioDropdown(
            label = stringResource(R.string.portrait_retouch_redeye_label),
            options = RedEyeFixMode.entries.map { StudioOption(it, stringResource(it.labelRes)) },
            selected = r.redEyeMode,
            onSelect = viewModel::setRedEyeMode
        )
        LabeledSlider(stringResource(R.string.portrait_retouch_teeth_whiten), r.teethWhitening, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(teethWhitening = v) }
        }
        LabeledSlider(stringResource(R.string.portrait_retouch_jaw_refine), r.jawRefine, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(jawRefine = v) }
        }
        LabeledSlider(stringResource(R.string.portrait_retouch_smile_lift), r.smileLift, 0f..1f) { v ->
            viewModel.updateRetouch { it.copy(smileLift = v) }
        }

        // GFPGAN Blend Section
        HorizontalDivider()
        Text(stringResource(R.string.portrait_retouch_gfpgan_blend), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        if (!state.hasGfpgan) {
            Text(
                text = stringResource(R.string.portrait_retouch_gfpgan_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (onOpenGfpganModels != null) {
                OutlinedButton(onClick = onOpenGfpganModels, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.ai_action_download_model))
                }
            }
        } else {
            if (!state.gfpganCacheReady) {
                Button(
                    onClick = viewModel::prepareGfpganCache,
                    enabled = !state.isPreparingGfpgan && state.faceCount > 0,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text(
                        stringResource(
                            if (state.isPreparingGfpgan) R.string.portrait_status_gfpgan_running
                            else R.string.portrait_retouch_gfpgan_prepare
                        )
                    )
                }
            } else {
                LabeledSlider(
                    label = "${stringResource(R.string.portrait_retouch_gfpgan_blend)} (${(r.gfpganBlend * 100f).toInt()}%)",
                    value = r.gfpganBlend,
                    range = 0f..1f
                ) { v ->
                    viewModel.updateRetouch { it.copy(gfpganBlend = v) }
                }
            }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        SuiteSlider(value = value, onValueChange = onChange, valueRange = range)
    }
}
