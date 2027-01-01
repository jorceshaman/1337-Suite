package com.danielsapps.suite1337.ui.gallery.viewer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.player.ActivePlayerEngine
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.core.player.PlayerTrackOption
import com.danielsapps.suite1337.ui.viewer.TrackOptionRow

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VlcTrackAndSyncSheet(
    playerState: HybridPlayerState,
    onSelectAudioTrack: (PlayerTrackOption) -> Unit,
    onSelectSubtitleTrack: (PlayerTrackOption?) -> Unit,
    onStepAudioDelayMs: (Long) -> Unit,
    onResetAudioDelayMs: () -> Unit,
    onStepSubtitleDelayMs: (Long) -> Unit,
    onResetSubtitleDelayMs: () -> Unit,
    onSwitchToLibVlc: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.viewer_tracks_sync_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            // Audio Tracks
            Text(
                text = stringResource(R.string.viewer_tracks_audio_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            if (playerState.audioTracks.isEmpty()) {
                Text(
                    text = stringResource(R.string.viewer_tracks_audio_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                playerState.audioTracks.forEach { track ->
                    TrackOptionRow(
                        label = track.label,
                        selected = track.isSelected,
                        onClick = { onSelectAudioTrack(track) }
                    )
                }
            }

            HorizontalDivider()

            // Subtitle Tracks
            Text(
                text = stringResource(R.string.viewer_tracks_subtitle_heading),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            val anySubSelected = playerState.subtitleTracks.any { it.isSelected }
            TrackOptionRow(
                label = stringResource(R.string.viewer_tracks_subtitles_off),
                selected = !anySubSelected,
                onClick = { onSelectSubtitleTrack(null) }
            )
            if (playerState.subtitleTracks.isEmpty()) {
                Text(
                    text = stringResource(R.string.viewer_tracks_subtitles_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                playerState.subtitleTracks.forEach { track ->
                    TrackOptionRow(
                        label = track.label,
                        selected = track.isSelected,
                        onClick = { onSelectSubtitleTrack(track) }
                    )
                }
            }

            HorizontalDivider()

            // ±50 ms Audio Delay Sync
            DelaySyncStepperRow(
                title = stringResource(R.string.viewer_audio_delay_title),
                delayMs = playerState.audioDelayMs,
                onMinus = { onStepAudioDelayMs(-50L) },
                onPlus = { onStepAudioDelayMs(50L) },
                onReset = onResetAudioDelayMs
            )

            // ±50 ms Subtitle Delay Sync
            DelaySyncStepperRow(
                title = stringResource(R.string.viewer_subtitle_delay_title),
                delayMs = playerState.subtitleDelayMs,
                onMinus = { onStepSubtitleDelayMs(-50L) },
                onPlus = { onStepSubtitleDelayMs(50L) },
                onReset = onResetSubtitleDelayMs
            )

            if (playerState.activeEngine == ActivePlayerEngine.EXO_PLAYER &&
                (playerState.audioDelayMs < 0L || playerState.subtitleDelayMs < 0L)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.viewer_delay_switch_vlc_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onSwitchToLibVlc, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.viewer_delay_switch_vlc_btn))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DelaySyncStepperRow(
    title: String,
    delayMs: Long,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onReset: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                text = stringResource(R.string.viewer_delay_value_ms, delayMs.toInt()),
                style = MaterialTheme.typography.labelLarge,
                color = if (delayMs != 0L) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Bold
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = onMinus, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.viewer_delay_minus_50))
            }
            OutlinedButton(onClick = onPlus, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.viewer_delay_plus_50))
            }
            if (delayMs != 0L) {
                TextButton(onClick = onReset, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.viewer_delay_reset))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VlcSleepTimerDialog(
    remainingSeconds: Int?,
    sleepAtEndOfVideo: Boolean,
    onSelectMinutes: (Int?) -> Unit,
    onSelectEndOfVideo: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.viewer_sleep_timer_title)) },
        text = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !sleepAtEndOfVideo && (remainingSeconds == null || remainingSeconds <= 0),
                    onClick = { onSelectMinutes(null); onDismiss() },
                    label = { Text(stringResource(R.string.viewer_sleep_timer_off)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                listOf(10, 15, 30, 45, 60).forEach { min ->
                    FilterChip(
                        selected = !sleepAtEndOfVideo && remainingSeconds != null &&
                            ((remainingSeconds + 59) / 60) == min,
                        onClick = { onSelectMinutes(min); onDismiss() },
                        label = { Text(stringResource(R.string.viewer_sleep_timer_minutes, min)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
                FilterChip(
                    selected = sleepAtEndOfVideo,
                    onClick = { onSelectEndOfVideo(); onDismiss() },
                    label = { Text(stringResource(R.string.viewer_sleep_timer_end_video)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.common_dismiss))
            }
        }
    )
}
