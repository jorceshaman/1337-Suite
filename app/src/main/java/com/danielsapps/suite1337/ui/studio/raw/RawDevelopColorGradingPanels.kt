package com.danielsapps.suite1337.ui.studio.raw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Colorize
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.color.LutEntryInfo
import com.danielsapps.suite1337.core.studio.raw.ColorWheelGrade
import com.danielsapps.suite1337.core.studio.raw.CurveControlPoint
import com.danielsapps.suite1337.core.studio.raw.HslColorChannel
import com.danielsapps.suite1337.core.studio.raw.RawLightroomGradingEngine
import com.danielsapps.suite1337.core.studio.raw.RgbCurveChannel
import com.danielsapps.suite1337.ui.components.LutGradingStripCard
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawCurvesAndOpticsPanel(
    state: RawDevelopUiState,
    viewModel: RawDevelopViewModel
) {
    val g = state.params.grading
    val ch = state.activeCurveChannel
    val pts = g.rgbCurves.pointsFor(ch)
    val curveColor = when (ch) {
        RgbCurveChannel.MASTER -> Color.White
        RgbCurveChannel.RED -> Color(0xFFFF5252)
        RgbCurveChannel.GREEN -> Color(0xFF69F0AE)
        RgbCurveChannel.BLUE -> Color(0xFF448AFF)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lr_curve_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RgbCurveChannel.entries.forEach { c ->
                    FilterChip(
                        selected = ch == c,
                        onClick = { viewModel.setActiveCurveChannel(c) },
                        label = { Text(stringResource(c.labelRes)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
            SplineCurveCanvas(
                points = pts,
                strokeColor = curveColor,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(176.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF141414))
            )
            val labels = listOf(
                R.string.raw_curve_black_pt,
                R.string.raw_curve_shadow_pt,
                R.string.raw_curve_mid_pt,
                R.string.raw_curve_high_pt,
                R.string.raw_curve_white_pt
            )
            val normalizedPts = remember(pts) {
                if (pts.size == 5) pts else listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { CurveControlPoint(it, pts.firstOrNull { p -> kotlin.math.abs(p.x - it) < 0.1f }?.y ?: it) }
            }
            labels.forEachIndexed { idx, resId ->
                val pt = normalizedPts[idx]
                RawLabeledSlider(
                    label = stringResource(resId, (pt.y * 100f).roundToInt()),
                    value = pt.y,
                    range = 0f..1f
                ) { nextY ->
                    val updated = normalizedPts.toMutableList().apply { this[idx] = CurveControlPoint(idx * 0.25f, nextY) }
                    viewModel.updateRgbCurvePoints(ch, updated)
                }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        val o = g.optics
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lr_optics_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            RawLabeledSlider(stringResource(R.string.lr_dehaze_fmt, signedPct(o.dehaze)), o.dehaze, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(dehaze = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_clarity_fmt, signedPct(o.clarity)), o.clarity, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(clarity = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_texture_fmt, signedPct(o.texture)), o.texture, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(texture = v))) }
            }
            HorizontalDivider()
            RawLabeledSlider(stringResource(R.string.lr_ca_red_cyan_fmt, signedPct(o.caRedCyan)), o.caRedCyan, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(caRedCyan = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_ca_blue_yellow_fmt, signedPct(o.caBlueYellow)), o.caBlueYellow, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(caBlueYellow = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_lens_distortion_fmt, signedPct(o.lensDistortion)), o.lensDistortion, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(lensDistortion = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_lens_vignette_fmt, signedPct(o.lensVignette)), o.lensVignette, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(lensVignette = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_vignette_midpoint_fmt, (o.vignetteMidpoint * 100f).roundToInt()), o.vignetteMidpoint, 0.15f..0.90f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(optics = it.grading.optics.copy(vignetteMidpoint = v))) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RawHslAndWheelsPanel(
    state: RawDevelopUiState,
    viewModel: RawDevelopViewModel,
    onImportLutClick: () -> Unit,
    onDeleteLut: (LutEntryInfo) -> Unit
) {
    val g = state.params.grading
    val selCh = state.activeHslChannel
    val adj = g.hsl.adjustmentFor(selCh)

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.lr_hsl_mixer_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HslColorChannel.entries.forEach { ch ->
                    val selected = ch == selCh
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color(ch.swatchArgb))
                            .border(if (selected) 3.dp else 1.dp, if (selected) Color.White else Color.Black.copy(alpha = 0.4f), CircleShape)
                            .clickable { viewModel.setActiveHslChannel(ch) }
                    )
                }
            }
            Text(stringResource(selCh.labelRes), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            RawLabeledSlider(stringResource(R.string.lr_hsl_hue_fmt, signedPct(adj.hue)), adj.hue, -1f..1f) { v ->
                viewModel.updateHslChannel(selCh) { it.copy(hue = v) }
            }
            RawLabeledSlider(stringResource(R.string.lr_hsl_sat_fmt, signedPct(adj.saturation)), adj.saturation, -1f..1f) { v ->
                viewModel.updateHslChannel(selCh) { it.copy(saturation = v) }
            }
            RawLabeledSlider(stringResource(R.string.lr_hsl_lum_fmt, signedPct(adj.luminance)), adj.luminance, -1f..1f) { v ->
                viewModel.updateHslChannel(selCh) { it.copy(luminance = v) }
            }

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                FilterChip(
                    selected = state.isPointColorEyedropperActive,
                    onClick = viewModel::togglePointColorEyedropper,
                    leadingIcon = { Icon(Icons.Default.Colorize, null, Modifier.size(18.dp)) },
                    label = { Text(stringResource(R.string.lr_point_color_pick)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                val pt = g.hsl.pointColor
                if (pt != null) {
                    Text(stringResource(R.string.lr_point_color_hue_fmt, pt.targetHueDeg.roundToInt()), modifier = Modifier.weight(1f))
                    SuiteSwitch(checked = pt.enabled, onCheckedChange = { en -> viewModel.updatePointColor { it.copy(enabled = en) } })
                }
            }
            g.hsl.pointColor?.takeIf { it.enabled }?.let { pt ->
                RawLabeledSlider(stringResource(R.string.lr_hsl_hue_fmt, signedPct(pt.hueShift)), pt.hueShift, -1f..1f) { v -> viewModel.updatePointColor { it.copy(hueShift = v) } }
                RawLabeledSlider(stringResource(R.string.lr_hsl_sat_fmt, signedPct(pt.satShift)), pt.satShift, -1f..1f) { v -> viewModel.updatePointColor { it.copy(satShift = v) } }
                RawLabeledSlider(stringResource(R.string.lr_hsl_lum_fmt, signedPct(pt.lumShift)), pt.lumShift, -1f..1f) { v -> viewModel.updatePointColor { it.copy(lumShift = v) } }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        val w = g.colorWheels
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.lr_wheels_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ColorWheelWidget(stringResource(R.string.lr_wheel_shadows), w.shadows, Modifier.weight(1f)) { viewModel.updateColorWheel("shadows", it) }
                ColorWheelWidget(stringResource(R.string.lr_wheel_midtones), w.midtones, Modifier.weight(1f)) { viewModel.updateColorWheel("midtones", it) }
                ColorWheelWidget(stringResource(R.string.lr_wheel_highlights), w.highlights, Modifier.weight(1f)) { viewModel.updateColorWheel("highlights", it) }
            }
            RawLabeledSlider(stringResource(R.string.lr_wheel_balance_fmt, signedPct(w.balance)), w.balance, -1f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(colorWheels = it.grading.colorWheels.copy(balance = v))) }
            }
            RawLabeledSlider(stringResource(R.string.lr_wheel_blending_fmt, (w.blending * 100f).roundToInt()), w.blending, 0f..1f) { v ->
                viewModel.updateParams { it.copy(grading = it.grading.copy(colorWheels = it.grading.colorWheels.copy(blending = v))) }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RawLabeledSlider(stringResource(R.string.raw_vibrance_label, signedPct(state.params.vibrance)), state.params.vibrance, -1f..1f) { v ->
                viewModel.updateParams { it.copy(vibrance = v) }
            }
            RawLabeledSlider(stringResource(R.string.raw_saturation_label, signedPct(state.params.saturation)), state.params.saturation, -1f..1f) { v ->
                viewModel.updateParams { it.copy(saturation = v) }
            }
        }
    }

    LutGradingStripCard(
        luts = state.availableLuts,
        swatches = state.lutSwatches,
        selectedLutPath = state.params.lutFilePath,
        intensity = state.params.lutIntensity,
        onImportLutClick = onImportLutClick,
        onSelectLut = { path -> viewModel.updateParams { it.copy(lutFilePath = path) } },
        onIntensityChange = { alpha -> viewModel.updateParams { it.copy(lutIntensity = alpha) } },
        onDeleteLut = onDeleteLut
    )
}

@Composable
private fun ColorWheelWidget(
    label: String,
    grade: ColorWheelGrade,
    modifier: Modifier = Modifier,
    onChange: (ColorWheelGrade) -> Unit
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .pointerInput(grade.luminance) {
                    fun updateAt(pos: Offset) {
                        val cx = size.width * 0.5f; val cy = size.height * 0.5f
                        val r = minOf(cx, cy).coerceAtLeast(1f)
                        val dx = pos.x - cx; val dy = pos.y - cy
                        val dist = (hypot(dx, dy) / r).coerceIn(0f, 1f)
                        val deg = ((atan2(dy, dx) * (180.0 / PI)).toFloat() + 360f) % 360f
                        onChange(grade.copy(hueDeg = deg, saturation = dist))
                    }
                    detectTapGestures { updateAt(it) }
                }
                .pointerInput(grade.luminance) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val cx = size.width * 0.5f; val cy = size.height * 0.5f
                        val r = minOf(cx, cy).coerceAtLeast(1f)
                        val dx = change.position.x - cx; val dy = change.position.y - cy
                        val dist = (hypot(dx, dy) / r).coerceIn(0f, 1f)
                        val deg = ((atan2(dy, dx) * (180.0 / PI)).toFloat() + 360f) % 360f
                        onChange(grade.copy(hueDeg = deg, saturation = dist))
                    }
                }
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val r = size.minDimension * 0.5f
                val c = Offset(size.width * 0.5f, size.height * 0.5f)
                drawCircle(
                    brush = Brush.sweepGradient(
                        listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                        center = c
                    ),
                    radius = r
                )
                drawCircle(
                    brush = Brush.radialGradient(listOf(Color(0xFF888888), Color.Transparent), center = c, radius = r),
                    radius = r
                )
                val rad = grade.hueDeg * (PI / 180.0)
                val px = c.x + cos(rad).toFloat() * grade.saturation * r
                val py = c.y + sin(rad).toFloat() * grade.saturation * r
                drawCircle(color = Color.White, radius = 8f, center = Offset(px, py))
                drawCircle(color = Color.Black, radius = 5f, center = Offset(px, py), style = Stroke(width = 2f))
            }
        }
        SuiteSlider(
            value = grade.luminance,
            onValueChange = { onChange(grade.copy(luminance = it)) },
            valueRange = -1f..1f,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
internal fun SplineCurveCanvas(
    points: List<CurveControlPoint>,
    strokeColor: Color,
    modifier: Modifier = Modifier
) {
    val curveLut = remember(points) { RawLightroomGradingEngine.buildMonotoneSplineLut(points, 129) }
    val path = remember { Path() }
    Canvas(modifier = modifier.padding(10.dp)) {
        val w = size.width; val h = size.height
        val grid = Color.White.copy(alpha = 0.16f)
        for (i in 1..3) {
            val f = i * 0.25f
            drawLine(grid, Offset(w * f, 0f), Offset(w * f, h), 1f)
            drawLine(grid, Offset(0f, h * f), Offset(w, h * f), 1f)
        }
        drawLine(Color.White.copy(alpha = 0.30f), Offset(0f, h), Offset(w, 0f), 1.5f)
        path.rewind()
        val last = curveLut.lastIndex.coerceAtLeast(1)
        path.moveTo(0f, h * (1f - curveLut[0]))
        for (i in 1..last) path.lineTo((i.toFloat() / last) * w, h * (1f - curveLut[i]))
        drawPath(path, color = strokeColor, style = Stroke(width = 4f))
        points.forEach { pt ->
            val ax = pt.x * w; val ay = (1f - pt.y) * h
            drawCircle(Color.White, radius = 7f, center = Offset(ax, ay))
            drawCircle(strokeColor, radius = 4f, center = Offset(ax, ay))
        }
    }
}

@Composable
internal fun RawLabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onValueChange: (Float) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
        SuiteSlider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onValueChange, valueRange = range)
    }
}

internal fun signedPct(v: Float): String {
    val pct = (v * 100f).roundToInt()
    return if (pct > 0) "+$pct" else pct.toString()
}
