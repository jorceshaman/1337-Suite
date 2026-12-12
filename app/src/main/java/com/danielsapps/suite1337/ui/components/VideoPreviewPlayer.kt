package com.danielsapps.suite1337.ui.components

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.player.HybridMediaPlayer
import com.danielsapps.suite1337.core.player.HybridPlayerSurface
import kotlinx.coroutines.delay

@Composable
fun VideoPreviewPlayer(
    uri: Uri,
    startMs: Long = 0L,
    endMs: Long? = null,
    playbackSpeed: Float = 1.0f,
    seekRequestMs: Long? = null,
    onPositionChanged: (Long) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val hybridPlayer = remember(context) { HybridMediaPlayer(context) }
    val playerState by hybridPlayer.state.collectAsStateWithLifecycle()

    LaunchedEffect(uri) {
        hybridPlayer.load(
            uri = uri,
            startPositionMs = startMs.coerceAtLeast(0L),
            autoPlay = false
        )
    }

    LaunchedEffect(playbackSpeed) {
        hybridPlayer.setPlaybackSpeed(playbackSpeed.coerceIn(0.25f, 4.0f))
    }

    LaunchedEffect(seekRequestMs) {
        if (seekRequestMs != null && seekRequestMs >= 0L) {
            hybridPlayer.seekTo(seekRequestMs)
            onPositionChanged(seekRequestMs)
        }
    }

    DisposableEffect(hybridPlayer, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                hybridPlayer.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            hybridPlayer.release()
        }
    }

    LaunchedEffect(hybridPlayer, playerState.isPlaying, startMs, endMs) {
        if (!playerState.isPlaying) {
            onPositionChanged(hybridPlayer.pollPlaybackPosition())
            return@LaunchedEffect
        }
        while (true) {
            val pos = hybridPlayer.pollPlaybackPosition()
            onPositionChanged(pos)
            if (endMs != null && pos >= endMs) {
                hybridPlayer.pause()
                hybridPlayer.seekTo(startMs.coerceAtLeast(0L))
            }
            delay(80L)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        HybridPlayerSurface(
            player = hybridPlayer,
            showEngineBadge = true,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(14.dp))
        )

        playerState.errorMessage?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalIconButton(
                    onClick = {
                        if (playerState.isPlaying) {
                            hybridPlayer.pause()
                        } else {
                            val current = hybridPlayer.currentPositionMs()
                            if (endMs != null && current >= endMs - 50L) {
                                hybridPlayer.seekTo(startMs.coerceAtLeast(0L))
                            } else if (current < startMs) {
                                hybridPlayer.seekTo(startMs.coerceAtLeast(0L))
                            }
                            hybridPlayer.play()
                        }
                    }
                ) {
                    Icon(
                        imageVector = if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(
                            if (playerState.isPlaying) R.string.video_preview_pause else R.string.video_preview_play
                        )
                    )
                }

                FilledTonalIconButton(
                    onClick = {
                        val target = startMs.coerceAtLeast(0L)
                        hybridPlayer.seekTo(target)
                        onPositionChanged(target)
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Replay,
                        contentDescription = stringResource(R.string.video_preview_jump_start)
                    )
                }
            }

            Text(
                text = stringResource(
                    R.string.video_preview_playhead,
                    MediaMetadataInfo.formatDurationMs(playerState.positionMs)
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
