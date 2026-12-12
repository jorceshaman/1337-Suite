package com.danielsapps.suite1337.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.TimeRangeMs
import java.util.Locale

/**
 * Interactive visual waveform & multi-cut ripple-delete timeline.
 *
 * Users scrub or play to mark A/B millisecond bounds, ripple-delete middle cut segments
 * (joining all kept clips seamlessly in one pass), and adjust logarithmic `afade` in/out sliders.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WaveformMultiCutTimelineCard(
    waveformPeaks: List<Float>,
    durationMs: Long,
    playheadMs: Long,
    isPlaying: Boolean,
    selectionStartMs: Long,
    selectionEndMs: Long,
    keptSegments: List<TimeRangeMs>,
    canUndoCut: Boolean,
    audioFadeInMs: Long,
    audioFadeOutMs: Long,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onSetMarkerA: () -> Unit,
    onSetMarkerB: () -> Unit,
    onNudgeMarkerA: (Long) -> Unit,
    onNudgeMarkerB: (Long) -> Unit,
    onKeepOnlySelection: () -> Unit,
    onRippleDeleteSelection: () -> Unit,
    onUndoCut: () -> Unit,
    onResetCuts: () -> Unit,
    onFadeInChange: (Long) -> Unit,
    onFadeOutChange: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    val effectiveKept = if (keptSegments.isEmpty()) {
        listOf(TimeRangeMs(0L, safeDuration))
    } else {
        keptSegments
    }
    val keptTotalMs = effectiveKept.sumOf { it.durationMs }

    val activeWaveColor = MaterialTheme.colorScheme.primary
    val cutWaveColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val selectionTint = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.50f)
    val playheadColor = MaterialTheme.colorScheme.error
    val markerColor = MaterialTheme.colorScheme.tertiary

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.timeline_title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    val segCountText = pluralStringResource(
                        R.plurals.timeline_kept_segments_count,
                        effectiveKept.size,
                        effectiveKept.size
                    )
                    Text(
                        text = stringResource(
                            R.string.timeline_kept_summary,
                            formatPreciseTime(keptTotalMs),
                            formatPreciseTime(safeDuration),
                            segCountText
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onTogglePlayPause) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.timeline_pause_cd else R.string.timeline_play_cd
                        )
                    )
                }
            }

            // Visual Waveform + Kept / Cut overlay + A/B handles + Playhead (pinned LTR for media time)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val peaks = if (waveformPeaks.isNotEmpty()) waveformPeaks else List(64) { 0.35f }
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .pointerInput(safeDuration) {
                            detectTapGestures { offset ->
                                val fraction = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                onSeekToMs((fraction * safeDuration).toLong())
                            }
                        }
                        .pointerInput(safeDuration) {
                            detectHorizontalDragGestures { change, _ ->
                                change.consume()
                                val fraction = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                onSeekToMs((fraction * safeDuration).toLong())
                            }
                        }
                ) {
                    val w = size.width.coerceAtLeast(1f)
                    val h = size.height.coerceAtLeast(1f)
                    val midY = h / 2f

                    // Selection band [A..B]
                    val selStartX = (selectionStartMs.toFloat() / safeDuration) * w
                    val selEndX = (selectionEndMs.toFloat() / safeDuration) * w
                    if (selEndX > selStartX) {
                        drawRoundRect(
                            color = selectionTint,
                            topLeft = Offset(selStartX, 0f),
                            size = Size(selEndX - selStartX, h),
                            cornerRadius = CornerRadius(6f, 6f)
                        )
                    }

                    // Waveform bars colored by kept vs cut-out segments
                    val count = peaks.size.coerceAtLeast(1)
                    val slotWidth = w / count
                    val barWidth = (slotWidth * 0.65f).coerceAtLeast(2f)
                    peaks.forEachIndexed { idx, peak ->
                        val barTimeMs = ((idx + 0.5f) / count * safeDuration).toLong()
                        val isKept = effectiveKept.any { barTimeMs in it.startMs..it.endMs }
                        val barHeight = (peak.coerceIn(0.08f, 1f) * (h * 0.86f)).coerceAtLeast(4f)
                        val left = idx * slotWidth + (slotWidth - barWidth) / 2f
                        drawRoundRect(
                            color = if (isKept) activeWaveColor else cutWaveColor,
                            topLeft = Offset(left, midY - barHeight / 2f),
                            size = Size(barWidth, barHeight),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }

                    // A & B boundary lines
                    drawLine(
                        color = markerColor,
                        start = Offset(selStartX, 0f),
                        end = Offset(selStartX, h),
                        strokeWidth = 3f
                    )
                    drawLine(
                        color = markerColor,
                        start = Offset(selEndX, 0f),
                        end = Offset(selEndX, h),
                        strokeWidth = 3f
                    )

                    // Playhead line
                    val playX = (playheadMs.coerceIn(0L, safeDuration).toFloat() / safeDuration) * w
                    drawLine(
                        color = playheadColor,
                        start = Offset(playX, 0f),
                        end = Offset(playX, h),
                        strokeWidth = 4f
                    )
                }
            }

            // Millisecond time readout row
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.timeline_playhead, formatPreciseTime(playheadMs)),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = stringResource(R.string.timeline_marker_a, formatPreciseTime(selectionStartMs)),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.timeline_marker_b, formatPreciseTime(selectionEndMs)),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            }

            // A/B pinning + millisecond nudge buttons (wrapping cleanly at 2.0x font scale)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onSetMarkerA,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.timeline_set_start_a))
                }
                OutlinedButton(
                    onClick = onSetMarkerB,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.timeline_set_end_b))
                }
                AssistChip(
                    onClick = { onNudgeMarkerA(-100L) },
                    label = { Text(stringResource(R.string.timeline_a_minus_100ms)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { onNudgeMarkerA(100L) },
                    label = { Text(stringResource(R.string.timeline_a_plus_100ms)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { onNudgeMarkerB(-100L) },
                    label = { Text(stringResource(R.string.timeline_b_minus_100ms)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                AssistChip(
                    onClick = { onNudgeMarkerB(100L) },
                    label = { Text(stringResource(R.string.timeline_b_plus_100ms)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }

            // Multi-Cut / Ripple Delete controls
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onKeepOnlySelection,
                    enabled = selectionEndMs > selectionStartMs + 100L,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.ContentCut, contentDescription = null)
                    Text(" " + stringResource(R.string.timeline_trim_to_ab))
                }
                OutlinedButton(
                    onClick = onRippleDeleteSelection,
                    enabled = selectionEndMs > selectionStartMs + 100L,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.ContentCut, contentDescription = null)
                    Text(" " + stringResource(R.string.timeline_ripple_delete_ab))
                }
                if (canUndoCut) {
                    AssistChip(
                        onClick = onUndoCut,
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null) },
                        label = { Text(stringResource(R.string.timeline_undo_cut)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                if (keptSegments.isNotEmpty()) {
                    AssistChip(
                        onClick = onResetCuts,
                        leadingIcon = { Icon(Icons.Default.RestartAlt, contentDescription = null) },
                        label = { Text(stringResource(R.string.timeline_reset_cuts)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            // Kept segment chips
            if (effectiveKept.size > 1 || (effectiveKept.size == 1 && (effectiveKept[0].startMs > 0L || effectiveKept[0].endMs < safeDuration))) {
                Text(
                    text = stringResource(R.string.timeline_kept_segments_heading),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    effectiveKept.forEachIndexed { idx, seg ->
                        AssistChip(
                            onClick = { onSeekToMs(seg.startMs) },
                            label = {
                                Text(
                                    stringResource(
                                        R.string.timeline_segment_item,
                                        idx + 1,
                                        formatPreciseTime(seg.startMs),
                                        formatPreciseTime(seg.endMs)
                                    )
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            // Logarithmic Audio Fade In / Fade Out sliders
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val fadeInText = if (audioFadeInMs <= 0L) {
                    stringResource(R.string.timeline_fade_off)
                } else {
                    stringResource(R.string.timeline_fade_sec, String.format(Locale.US, "%.1f", audioFadeInMs / 1000.0))
                }
                val fadeOutText = if (audioFadeOutMs <= 0L) {
                    stringResource(R.string.timeline_fade_off)
                } else {
                    stringResource(R.string.timeline_fade_sec, String.format(Locale.US, "%.1f", audioFadeOutMs / 1000.0))
                }
                Text(
                    text = stringResource(R.string.timeline_fade_in, fadeInText),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = audioFadeInMs.toFloat().coerceIn(0f, 5000f),
                    onValueChange = { onFadeInChange((it / 100f).toLong() * 100L) },
                    valueRange = 0f..5000f
                )
                Text(
                    text = stringResource(R.string.timeline_fade_out, fadeOutText),
                    style = MaterialTheme.typography.labelMedium
                )
                SuiteSlider(
                    value = audioFadeOutMs.toFloat().coerceIn(0f, 5000f),
                    onValueChange = { onFadeOutChange((it / 100f).toLong() * 100L) },
                    valueRange = 0f..5000f
                )
            }
        }
    }
}

private fun formatPreciseTime(ms: Long): String {
    val clamped = ms.coerceAtLeast(0L)
    val totalSec = clamped / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val millis = clamped % 1000L
    return String.format(Locale.US, "%02d:%02d.%03d", mins, secs, millis)
}
