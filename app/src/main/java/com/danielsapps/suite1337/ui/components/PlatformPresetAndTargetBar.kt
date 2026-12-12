package com.danielsapps.suite1337.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import com.danielsapps.suite1337.ui.components.SuiteSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.TrimWindowMath
import com.danielsapps.suite1337.core.share.ShareMediaKind
import com.danielsapps.suite1337.core.share.SharePlatformPreset
import com.danielsapps.suite1337.core.ui.UiText
import kotlin.math.abs

/**
 * Horizontal chip strip of shared platform presets (`None / Custom`, `Discord 20 MB`,
 * `WhatsApp Chat`, `Instagram Reels`, `TikTok`, `YouTube Shorts`, `X / Twitter`, etc.).
 */
@Composable
fun PlatformPresetChipRow(
    selectedPreset: SharePlatformPreset,
    mediaKind: ShareMediaKind,
    useSafeWhatsAppLimit: Boolean,
    onSelectPreset: (SharePlatformPreset) -> Unit,
    onToggleSafeWhatsAppLimit: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoFixHigh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.preset_bar_platform_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SharePlatformPreset.allPresets.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset.id == preset.id,
                        onClick = { onSelectPreset(preset) },
                        label = { Text(stringResource(preset.shortLabelRes)) }
                    )
                }
            }

            if (selectedPreset.id != SharePlatformPreset.NONE_CUSTOM.id) {
                val context = LocalContext.current
                Text(
                    text = "${stringResource(selectedPreset.labelRes)} — ${selectedPreset.summarySubtitle(context, mediaKind, useSafeWhatsAppLimit)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (selectedPreset.safeFallbackVideoBytes != null && mediaKind == ShareMediaKind.VIDEO) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.preset_bar_whatsapp_safe),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    SuiteSwitch(
                        checked = useSafeWhatsAppLimit,
                        onCheckedChange = onToggleSafeWhatsAppLimit
                    )
                }
            }
        }
    }
}

/**
 * Synced Max-Length selector + Locked-Window Timeline Scrubber + VLC-style `Set Start Here (A)` /
 * `Set End Here (B)` pin buttons + optional `Speed Up to Fit (<= 1.5x)` control.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MaxLengthAndWindowTrimCard(
    totalDurationMs: Long,
    startMs: Long,
    endMs: Long,
    playheadMs: Long,
    maxLengthMs: Long?,
    customMaxLengthInput: String,
    speedFactor: Float,
    showSpeedUpToFit: Boolean,
    onSelectMaxLengthMs: (Long?) -> Unit,
    onCustomMaxLengthChange: (String) -> Unit,
    onUpdateTrimRange: (Long, Long) -> Unit,
    onSlideWindow: (Long) -> Unit,
    onPinStartA: () -> Unit,
    onPinEndB: () -> Unit,
    onNudgeStart: (Long) -> Unit,
    onNudgeEnd: (Long) -> Unit,
    onApplySpeedFactor: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedDurationMs = (endMs - startMs).coerceAtLeast(0L)
    val effectiveExportDurationMs = (selectedDurationMs / speedFactor.coerceIn(0.25f, 4f)).toLong()
    val isWindowLocked = maxLengthMs != null && maxLengthMs > 0L && totalDurationMs > maxLengthMs
    val suggestedSpeed = if (showSpeedUpToFit && maxLengthMs != null && selectedDurationMs > maxLengthMs) {
        TrimWindowMath.computeSpeedUpToFitFactor(selectedDurationMs, maxLengthMs)
    } else null

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Timer,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = stringResource(R.string.preset_bar_window_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                val speedTag = stringResource(R.string.preset_bar_speed_tag, speedFactor)
                Text(
                    text = if (abs(speedFactor - 1f) > 0.01f) {
                        stringResource(
                            R.string.preset_bar_clip_dur_speed,
                            MediaMetadataInfo.formatDurationMs(effectiveExportDurationMs),
                            speedTag
                        )
                    } else {
                        stringResource(
                            R.string.preset_bar_clip_dur,
                            MediaMetadataInfo.formatDurationMs(selectedDurationMs)
                        )
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }

            // Max-Length quick presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val presets = listOf(
                    null to stringResource(R.string.preset_bar_dur_no_limit),
                    15_000L to stringResource(R.string.preset_bar_dur_15s),
                    30_000L to stringResource(R.string.preset_bar_dur_30s),
                    60_000L to stringResource(R.string.preset_bar_dur_60s),
                    90_000L to stringResource(R.string.preset_bar_dur_90s),
                    140_000L to stringResource(R.string.preset_bar_dur_2m20),
                    180_000L to stringResource(R.string.preset_bar_dur_3m)
                )
                presets.forEach { (dur, label) ->
                    FilterChip(
                        selected = maxLengthMs == dur,
                        onClick = { onSelectMaxLengthMs(dur) },
                        label = { Text(label) }
                    )
                }
            }

            // Custom MM:SS or seconds input
            OutlinedTextField(
                value = customMaxLengthInput,
                onValueChange = onCustomMaxLengthChange,
                label = { Text(stringResource(R.string.preset_bar_custom_len_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Start / Playhead / End readout + visual trim scrubber (pinned LTR for media time)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.preset_bar_a_time, MediaMetadataInfo.formatDurationMs(startMs)),
                    style = MaterialTheme.typography.labelMedium
                )
                Text(
                    text = stringResource(
                        R.string.preset_bar_playhead_time,
                        MediaMetadataInfo.formatDurationMs(playheadMs)
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = stringResource(R.string.preset_bar_b_time, MediaMetadataInfo.formatDurationMs(endMs)),
                    style = MaterialTheme.typography.labelMedium
                )
            }

            // Visual timeline bar showing active locked window + playhead marker
            if (totalDurationMs > 200L) {
                val trackColor = MaterialTheme.colorScheme.surface
                val windowColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                val borderColor = MaterialTheme.colorScheme.primary
                val playheadColor = MaterialTheme.colorScheme.tertiary
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(22.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    drawRoundRect(
                        color = trackColor,
                        topLeft = Offset.Zero,
                        size = Size(w, h),
                        cornerRadius = CornerRadius(6.dp.toPx())
                    )
                    val sFrac = (startMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
                    val eFrac = (endMs.toFloat() / totalDurationMs.toFloat()).coerceIn(sFrac, 1f)
                    val leftX = w * sFrac
                    val winW = (w * (eFrac - sFrac)).coerceAtLeast(4.dp.toPx())
                    drawRoundRect(
                        color = windowColor,
                        topLeft = Offset(leftX, 0f),
                        size = Size(winW, h),
                        cornerRadius = CornerRadius(6.dp.toPx())
                    )
                    // A and B end caps
                    drawRect(color = borderColor, topLeft = Offset(leftX, 0f), size = Size(3.dp.toPx(), h))
                    drawRect(
                        color = borderColor,
                        topLeft = Offset((leftX + winW - 3.dp.toPx()).coerceAtLeast(leftX), 0f),
                        size = Size(3.dp.toPx(), h)
                    )
                    // Playhead tick
                    val pFrac = (playheadMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
                    drawRect(
                        color = playheadColor,
                        topLeft = Offset(w * pFrac - 1.dp.toPx(), 0f),
                        size = Size(2.dp.toPx(), h)
                    )
                }

                // When Max Length is active and source exceeds it, provide a dedicated Slide Locked Window slider!
                if (isWindowLocked && maxLengthMs != null) {
                    val span = (endMs - startMs).coerceIn(TrimWindowMath.MIN_CLIP_MS, maxLengthMs)
                    val maxSlideStart = (totalDurationMs - span).coerceAtLeast(1L)
                    Text(
                        text = stringResource(
                            R.string.preset_bar_slide_window,
                            MediaMetadataInfo.formatDurationMs(span)
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    SuiteSlider(
                        value = startMs.toFloat().coerceIn(0f, maxSlideStart.toFloat()),
                        onValueChange = { onSlideWindow(it.toLong()) },
                        valueRange = 0f..maxSlideStart.toFloat(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SuiteRangeSlider(
                    value = startMs.toFloat()..endMs.toFloat(),
                    onValueChange = { range ->
                        onUpdateTrimRange(range.start.toLong(), range.endInclusive.toLong())
                    },
                    valueRange = 0f..totalDurationMs.toFloat(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            }

            // VLC-Style Pin Buttons (Set Start Here A / Set End Here B)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onPinStartA,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.preset_bar_pin_a))
                }
                OutlinedButton(
                    onClick = onPinEndB,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.Flag, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(R.string.preset_bar_pin_b))
                }
            }

            // Fine nudge controls
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { onNudgeStart(-100L) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.preset_bar_nudge_a_minus)) }
                OutlinedButton(
                    onClick = { onNudgeStart(100L) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.preset_bar_nudge_a_plus)) }
                OutlinedButton(
                    onClick = { onNudgeEnd(-100L) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.preset_bar_nudge_b_minus)) }
                OutlinedButton(
                    onClick = { onNudgeEnd(100L) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.preset_bar_nudge_b_plus)) }
            }

            // Optional Speed Up to Fit (<= 1.5x) suggestion
            if (showSpeedUpToFit && (suggestedSpeed != null || abs(speedFactor - 1f) > 0.01f)) {
                val activeSpeed = abs(speedFactor - 1f) > 0.01f
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            text = if (activeSpeed) {
                                stringResource(R.string.preset_bar_speed_active, speedFactor)
                            } else {
                                stringResource(R.string.preset_bar_speed_fit, suggestedSpeed ?: 1f)
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    SuiteSwitch(
                        checked = activeSpeed,
                        onCheckedChange = { checked ->
                            onApplySpeedFactor(if (checked) (suggestedSpeed ?: 1.25f) else 1.0f)
                        }
                    )
                }
            }
        }
    }
}

/**
 * Shared Manual vs. Target File Size switcher card with quick MB/KB chips, unit switcher,
 * `Lock Resolution` + `Strict Size Cap` toggles, and a live Auto-Adjusted Plan summary.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TargetFileSizeCard(
    useTargetSizeMode: Boolean,
    onToggleTargetSizeMode: (Boolean) -> Unit,
    targetSizeInput: String,
    onTargetSizeInputChange: (String) -> Unit,
    unitIsKb: Boolean,
    onUnitIsKbChange: (Boolean) -> Unit,
    quickPresetsMb: List<Double>,
    quickPresetsKb: List<Int> = emptyList(),
    showVideoOptions: Boolean = false,
    lockResolution: Boolean = false,
    onLockResolutionChange: ((Boolean) -> Unit)? = null,
    strictSizeCap: Boolean = false,
    onStrictSizeCapChange: ((Boolean) -> Unit)? = null,
    planSummaryLine: UiText? = null,
    planAlreadyFits: Boolean = false,
    planWarning: UiText? = null,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.preset_bar_sizing_mode),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = !useTargetSizeMode,
                        onClick = { onToggleTargetSizeMode(false) },
                        label = { Text(stringResource(R.string.preset_bar_mode_manual)) }
                    )
                    FilterChip(
                        selected = useTargetSizeMode,
                        onClick = { onToggleTargetSizeMode(true) },
                        label = { Text(stringResource(R.string.preset_bar_mode_target)) }
                    )
                }
            }

            if (useTargetSizeMode) {
                val unitLabel = stringResource(
                    if (unitIsKb) R.string.preset_bar_unit_kb else R.string.preset_bar_unit_mb
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = targetSizeInput,
                        onValueChange = onTargetSizeInputChange,
                        label = { Text(stringResource(R.string.preset_bar_target_input_label, unitLabel)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f)
                    )
                    FilterChip(
                        selected = !unitIsKb,
                        onClick = { onUnitIsKbChange(false) },
                        label = { Text(stringResource(R.string.preset_bar_unit_mb)) }
                    )
                    FilterChip(
                        selected = unitIsKb,
                        onClick = { onUnitIsKbChange(true) },
                        label = { Text(stringResource(R.string.preset_bar_unit_kb)) }
                    )
                }

                // Quick size chips
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (unitIsKb && quickPresetsKb.isNotEmpty()) {
                        quickPresetsKb.forEach { kb ->
                            FilterChip(
                                selected = targetSizeInput == kb.toString(),
                                onClick = { onTargetSizeInputChange(kb.toString()) },
                                label = { Text(stringResource(R.string.preset_bar_chip_kb, kb)) }
                            )
                        }
                    } else {
                        quickPresetsMb.forEach { mb ->
                            val label = if (mb % 1.0 == 0.0) "${mb.toInt()}" else mb.toString()
                            FilterChip(
                                selected = !unitIsKb && targetSizeInput == label,
                                onClick = {
                                    onUnitIsKbChange(false)
                                    onTargetSizeInputChange(label)
                                },
                                label = { Text(stringResource(R.string.preset_bar_chip_mb, label)) }
                            )
                        }
                    }
                }

                if (showVideoOptions) {
                    onLockResolutionChange?.let { cb ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.preset_bar_lock_res_title),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    stringResource(R.string.preset_bar_lock_res_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(checked = lockResolution, onCheckedChange = cb)
                        }
                    }
                    onStrictSizeCapChange?.let { cb ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.preset_bar_strict_cap_title),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    stringResource(R.string.preset_bar_strict_cap_sub),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SuiteSwitch(checked = strictSizeCap, onCheckedChange = cb)
                        }
                    }
                }

                val resolvedSummary = planSummaryLine?.asString()?.takeIf { it.isNotBlank() }
                if (resolvedSummary != null) {
                    Surface(
                        color = if (planAlreadyFits) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.preset_bar_auto_plan_heading),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = resolvedSummary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                val resolvedWarning = planWarning?.asString()?.takeIf { it.isNotBlank() }
                if (resolvedWarning != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = resolvedWarning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Parses either raw seconds (`"45"`) or `MM:SS` (`"1:30"`) into milliseconds.
 */
fun parseDurationInputMs(raw: String): Long? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return if (trimmed.contains(':')) {
        val parts = trimmed.split(':')
        if (parts.size != 2) return null
        val mins = parts[0].toLongOrNull() ?: return null
        val secs = parts[1].toLongOrNull() ?: return null
        ((mins * 60L) + secs).takeIf { it > 0L }?.times(1000L)
    } else {
        trimmed.toDoubleOrNull()?.takeIf { it > 0.25 }?.let { (it * 1000.0).toLong() }
    }
}
