package com.danielsapps.suite1337.ui.player

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.media.MediaFamily
import com.danielsapps.suite1337.core.player.ActivePlayerEngine
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.ui.theme._1337VideoEditorTheme

/**
 * Compact persistent mini-player docked directly above bottom navigation whenever
 * music, keygen tracker, MIDI, or audiobook playback is active. Tapping expands
 * [NowPlayingSheet].
 *
 * Uses flexible vertical sizing (`heightIn(min = 60.dp)`) and ellipsized single-line
 * text so `360dp` screens at `2.0x` font scaling never clip text.
 */
@Composable
fun MiniPlayerBar(
    session: FolderAudioSessionState,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSecondaryAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onFollowAlong: (() -> Unit)? = null
) {
    val track = session.currentTrack ?: return
    val progress = if (session.durationMs > 0L) {
        (session.positionMs.toFloat() / session.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    var subtitle = when {
        session.isVideoAudioHandoff -> stringResource(
            R.string.player_mini_bg_audio_sub,
            session.folderName.ifBlank { stringResource(session.activeEngine.labelRes) }
        )
        session.isAudiobookMode -> stringResource(
            R.string.player_mini_audiobook_sub,
            session.currentChapter?.title ?: stringResource(R.string.player_audiobook_label),
            session.playbackSpeed
        )
        else -> stringResource(
            R.string.player_mini_music_sub,
            session.folderName.ifBlank { stringResource(R.string.player_now_playing_label) },
            stringResource(session.activeEngine.labelRes)
        )
    }
    if (session.audioEffects.hasActiveEffects) {
        subtitle = stringResource(R.string.player_mini_with_dsp, subtitle)
    }
    session.sleepTimerRemainingMs?.let { rem ->
        val mins = ((rem + 59_999L) / 60_000L).coerceAtLeast(1L)
        subtitle = stringResource(R.string.player_mini_with_sleep, subtitle, mins)
    }

    Surface(
        tonalElevation = 6.dp,
        shadowElevation = 4.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (session.isAudiobookMode || session.isVideoAudioHandoff) {
                        Icons.Default.Headphones
                    } else {
                        Icons.Default.Audiotrack
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = track.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = onTogglePlayPause) {
                    Icon(
                        imageVector = if (session.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(
                            if (session.isPlaying) R.string.player_action_pause else R.string.player_action_play
                        )
                    )
                }

                IconButton(onClick = onSecondaryAction) {
                    Icon(
                        imageVector = if (session.isAudiobookMode) {
                            Icons.Default.Forward30
                        } else {
                            Icons.Default.SkipNext
                        },
                        contentDescription = stringResource(
                            if (session.isAudiobookMode) {
                                R.string.player_action_forward_30s_desc
                            } else {
                                R.string.player_action_next_track
                            }
                        )
                    )
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.player_action_close_mini)
                    )
                }
            }
            if (onFollowAlong != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    FilledTonalButton(
                        onClick = onFollowAlong,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                        Text(
                            text = stringResource(R.string.read_along_follow_along_btn),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, fontScale = 2.0f)
@Composable
private fun MiniPlayerBarLargeFontPreview() {
    val sampleTrack = GalleryMediaItem(
        id = "preview_1",
        mediaStoreId = null,
        uri = Uri.parse("file:///storage/emulated/0/Music/keygen_tune_final.xm"),
        displayName = "Razor1911_Cracktro_Theme_Final_Extended.xm",
        mimeType = "audio/x-xm",
        extension = "xm",
        sizeBytes = 64_000L,
        width = 0,
        height = 0,
        durationMs = 195_000L,
        dateModifiedSec = 0L,
        dateTakenMs = 0L,
        bucketId = "trackers",
        bucketName = "Keygen Trackers",
        relativePath = "Music/Trackers/",
        isVideo = false,
        mediaFamily = MediaFamily.TRACKER
    )
    _1337VideoEditorTheme {
        MiniPlayerBar(
            session = FolderAudioSessionState(
                folderName = "Keygen Trackers",
                currentTrack = sampleTrack,
                isPlaying = true,
                positionMs = 74_000L,
                durationMs = 195_000L,
                activeEngine = ActivePlayerEngine.LIB_VLC
            ),
            onExpand = {},
            onTogglePlayPause = {},
            onSecondaryAction = {},
            onDismiss = {}
        )
    }
}
