package com.danielsapps.suite1337.ui.music.booster

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine

/**
 * Compact `Boost` / `Boost +N%` pill surfaced in `NowPlayingSheet`, `InternetRadioScreen`,
 * and `MediaViewerScreen` audio/video controls whenever `AppFeature.VOLUME_BOOSTER` is visible.
 */
@Composable
fun VolumeBoosterQuickChip(
    boostPercent: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    darkOverlay: Boolean = false
) {
    val active = boostPercent > 0
    val label = if (active) {
        stringResource(R.string.booster_quick_chip_active, boostPercent)
    } else {
        stringResource(R.string.booster_quick_chip_off)
    }
    FilterChip(
        selected = active,
        onClick = onClick,
        leadingIcon = {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
        },
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        colors = if (darkOverlay) {
            FilterChipDefaults.filterChipColors(
                labelColor = Color.White,
                iconColor = Color.White,
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
            )
        } else {
            FilterChipDefaults.filterChipColors()
        },
        modifier = modifier.heightIn(min = 48.dp)
    )
}

/**
 * Lifecycle-safe binder attaching an active Media3/LibVLC playback `audioSessionId` to
 * [VolumeBoosterEngine] Tier 1 and releasing the reference immediately on disposal.
 */
@Composable
fun VolumeBoosterSessionBinder(
    engine: VolumeBoosterEngine?,
    sourceTag: String,
    audioSessionId: Int,
    isPlaying: Boolean,
    isVideo: Boolean = false,
    delegatedToPlaybackEffects: Boolean = false
) {
    LaunchedEffect(engine, sourceTag, audioSessionId, isPlaying, isVideo, delegatedToPlaybackEffects) {
        engine?.attachInAppSession(
            sourceTag = sourceTag,
            sessionId = audioSessionId,
            isPlaying = isPlaying,
            isVideo = isVideo,
            delegatedToPlaybackEffects = delegatedToPlaybackEffects
        )
    }
    DisposableEffect(engine, sourceTag) {
        onDispose { engine?.detachInAppSession(sourceTag) }
    }
}
