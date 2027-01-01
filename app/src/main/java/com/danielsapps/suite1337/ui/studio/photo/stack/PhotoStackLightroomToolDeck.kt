package com.danielsapps.suite1337.ui.studio.photo.stack

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.photo.stack.PhotoToolPayload
import com.danielsapps.suite1337.core.studio.raw.CurveControlPoint
import com.danielsapps.suite1337.core.studio.raw.HslColorChannel
import com.danielsapps.suite1337.core.studio.raw.LocalMaskComponent
import com.danielsapps.suite1337.core.studio.raw.LocalMaskSourceKind
import com.danielsapps.suite1337.core.studio.raw.MaskBooleanOp
import com.danielsapps.suite1337.core.studio.raw.NamedLocalMask
import com.danielsapps.suite1337.core.studio.raw.RgbCurveChannel
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.studio.raw.SplineCurveCanvas
import com.danielsapps.suite1337.ui.studio.raw.signedPct
import kotlin.math.roundToInt

/**
 * Compact Lightroom Mobile tool deck rendered inside [PhotoStackEditorScreen] for HSL Mixer,
 * 3-Way Color Wheels, RGB Spline Curves, and Composable Boolean Local Masks.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoStackLightroomToolDeck(
    payload: PhotoToolPayload,
    onUpdatePayload: ((PhotoToolPayload) -> PhotoToolPayload) -> Unit
) {
    when (payload) {
        is PhotoToolPayload.HslMixer -> {
            var activeCh by remember { mutableStateOf(HslColorChannel.RED) }
            val adj = payload.mixer.adjustmentFor(activeCh)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HslColorChannel.entries.forEach { ch ->
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(ch.swatchArgb))
                                .border(if (activeCh == ch) 3.dp else 1.dp, if (activeCh == ch) Color.White else Color.DarkGray, CircleShape)
                                .clickable { activeCh = ch }
                        )
                    }
                }
                StackSlider(stringResource(R.string.lr_hsl_hue_fmt, signedPct(adj.hue)), adj.hue, -1f..1f) { v ->
                    onUpdatePayload { (it as PhotoToolPayload.HslMixer).let { h -> h.copy(mixer = h.mixer.withChannel(activeCh, adj.copy(hue = v))) } }
                }
                StackSlider(stringResource(R.string.lr_hsl_sat_fmt, signedPct(adj.saturation)), adj.saturation, -1f..1f) { v ->
                    onUpdatePayload { (it as PhotoToolPayload.HslMixer).let { h -> h.copy(mixer = h.mixer.withChannel(activeCh, adj.copy(saturation = v))) } }
                }
                StackSlider(stringResource(R.string.lr_hsl_lum_fmt, signedPct(adj.luminance)), adj.luminance, -1f..1f) { v ->
                    onUpdatePayload { (it as PhotoToolPayload.HslMixer).let { h -> h.copy(mixer = h.mixer.withChannel(activeCh, adj.copy(luminance = v))) } }
                }
            }
        }
        is PhotoToolPayload.ColorWheels -> {
            var slot by remember { mutableStateOf("shadows") }
            val w = payload.wheels
            val cur = when (slot) {
                "shadows" -> w.shadows; "midtones" -> w.midtones; else -> w.highlights
            }
            fun updateCur(fn: (com.danielsapps.suite1337.core.studio.raw.ColorWheelGrade) -> com.danielsapps.suite1337.core.studio.raw.ColorWheelGrade) {
                onUpdatePayload { p ->
                    val cw = (p as PhotoToolPayload.ColorWheels).wheels
                    val next = when (slot) {
                        "shadows" -> cw.copy(shadows = fn(cw.shadows))
                        "midtones" -> cw.copy(midtones = fn(cw.midtones))
                        else -> cw.copy(highlights = fn(cw.highlights))
                    }
                    PhotoToolPayload.ColorWheels(next)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("shadows" to R.string.lr_wheel_shadows, "midtones" to R.string.lr_wheel_midtones, "highlights" to R.string.lr_wheel_highlights).forEach { (k, res) ->
                        FilterChip(selected = slot == k, onClick = { slot = k }, label = { Text(stringResource(res)) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                StackSlider(stringResource(R.string.lr_point_color_hue_fmt, cur.hueDeg.roundToInt()), cur.hueDeg, 0f..359f) { v -> updateCur { it.copy(hueDeg = v) } }
                StackSlider(stringResource(R.string.lr_hsl_sat_fmt, signedPct(cur.saturation)), cur.saturation, 0f..1f) { v -> updateCur { it.copy(saturation = v) } }
                StackSlider(stringResource(R.string.lr_hsl_lum_fmt, signedPct(cur.luminance)), cur.luminance, -1f..1f) { v -> updateCur { it.copy(luminance = v) } }
                StackSlider(stringResource(R.string.lr_wheel_balance_fmt, signedPct(w.balance)), w.balance, -1f..1f) { v ->
                    onUpdatePayload { PhotoToolPayload.ColorWheels((it as PhotoToolPayload.ColorWheels).wheels.copy(balance = v)) }
                }
            }
        }
        is PhotoToolPayload.RgbCurves -> {
            var ch by remember { mutableStateOf(RgbCurveChannel.MASTER) }
            val pts = payload.curves.pointsFor(ch)
            val norm5 = if (pts.size == 5) pts else listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { CurveControlPoint(it, it) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RgbCurveChannel.entries.forEach { c ->
                        FilterChip(selected = ch == c, onClick = { ch = c }, label = { Text(stringResource(c.labelRes)) }, modifier = Modifier.heightIn(min = 48.dp))
                    }
                }
                SplineCurveCanvas(
                    points = norm5,
                    strokeColor = when (ch) {
                        RgbCurveChannel.MASTER -> Color.White
                        RgbCurveChannel.RED -> Color(0xFFFF5252)
                        RgbCurveChannel.GREEN -> Color(0xFF69F0AE)
                        RgbCurveChannel.BLUE -> Color(0xFF448AFF)
                    },
                    modifier = Modifier.fillMaxWidth().height(92.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF18181A))
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1 to R.string.lr_wheel_shadows, 2 to R.string.lr_wheel_midtones, 3 to R.string.lr_wheel_highlights).forEach { (idx, lbl) ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(lbl), color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                            SuiteSlider(
                                value = norm5[idx].y,
                                onValueChange = { ny ->
                                    val next = norm5.toMutableList().apply { this[idx] = CurveControlPoint(idx * 0.25f, ny) }
                                    onUpdatePayload { PhotoToolPayload.RgbCurves((it as PhotoToolPayload.RgbCurves).curves.withChannel(ch, next)) }
                                },
                                valueRange = 0f..1f
                            )
                        }
                    }
                }
            }
        }
        is PhotoToolPayload.LocalMasks -> {
            val active = payload.masks.firstOrNull()
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        LocalMaskSourceKind.LINEAR_GRADIENT to MaskBooleanOp.ADD,
                        LocalMaskSourceKind.RADIAL_GRADIENT to MaskBooleanOp.ADD,
                        LocalMaskSourceKind.LUMINANCE_RANGE to MaskBooleanOp.INTERSECT,
                        LocalMaskSourceKind.COLOR_RANGE to MaskBooleanOp.ADD
                    ).forEach { (kind, op) ->
                        val defaultName = stringResource(R.string.lr_mask_default_name, payload.masks.size + 1)
                        AssistChip(
                            onClick = {
                                onUpdatePayload { p ->
                                    val lm = p as PhotoToolPayload.LocalMasks
                                    val cmp = LocalMaskComponent(kind = kind, op = op)
                                    val nextMasks = if (lm.masks.isEmpty()) {
                                        listOf(NamedLocalMask(name = defaultName, components = listOf(cmp)))
                                    } else {
                                        lm.masks.mapIndexed { i, m -> if (i == 0) m.copy(components = m.components + cmp) else m }
                                    }
                                    PhotoToolPayload.LocalMasks(nextMasks)
                                }
                            },
                            label = { Text(stringResource(kind.labelRes)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                if (active != null) {
                    val adj = active.adjustments
                    StackSlider(stringResource(R.string.lr_mask_exposure_fmt, signedPct(adj.exposureEv / 4f)), adj.exposureEv, -3f..3f) { v ->
                        onUpdatePayload { p ->
                            val lm = p as PhotoToolPayload.LocalMasks
                            PhotoToolPayload.LocalMasks(lm.masks.mapIndexed { i, m -> if (i == 0) m.copy(adjustments = m.adjustments.copy(exposureEv = v)) else m })
                        }
                    }
                    StackSlider(stringResource(R.string.lr_mask_contrast_fmt, signedPct(adj.contrast)), adj.contrast, -1f..1f) { v ->
                        onUpdatePayload { p ->
                            val lm = p as PhotoToolPayload.LocalMasks
                            PhotoToolPayload.LocalMasks(lm.masks.mapIndexed { i, m -> if (i == 0) m.copy(adjustments = m.adjustments.copy(contrast = v)) else m })
                        }
                    }
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun StackSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Color.LightGray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.45f))
        SuiteSlider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, modifier = Modifier.weight(0.55f))
    }
}
