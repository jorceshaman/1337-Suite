package com.danielsapps.suite1337.ui.explorer

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressPhase
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressState
import java.text.NumberFormat

/**
 * Compact single-line live thumbnail progress (`Generating thumbnails: 1,248 / 20,312 (6%)`) rendered in
 * the same status-strip slot as `"Scanning folder... N items found"`: a slim `2.dp` sky-blue determinate
 * bar, one ellipsized `12.sp` text line (safe at `200%` font scale) and a `48.dp` `Stop` button.
 */
@Composable
internal fun ExplorerThumbnailProgressStrip(
    state: ExplorerThumbnailProgressState,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.isVisible) return
    val numberFmt = remember { NumberFormat.getIntegerInstance() }
    val completed = numberFmt.format(state.completedCount)
    val total = numberFmt.format(state.totalEligibleCount)
    val statusText = when {
        state.isRecursive -> stringResource(
            when (state.phase) {
                ExplorerThumbnailProgressPhase.PAUSED_BY_USER -> R.string.explorer_thumb_progress_recursive_paused
                ExplorerThumbnailProgressPhase.PAUSED_FOR_TRANSFER -> R.string.explorer_thumb_progress_recursive_transfer
                ExplorerThumbnailProgressPhase.WAITING_FOR_NETWORK -> R.string.explorer_thumb_progress_recursive_network
                else -> R.string.explorer_thumb_progress_recursive
            },
            completed, total, state.recursiveFolderIndex, state.recursiveFolderTotal
        )
        state.isCompleteFlash -> stringResource(R.string.explorer_thumb_progress_ready)
        state.phase == ExplorerThumbnailProgressPhase.SEEDING_PREMADE ->
            stringResource(R.string.explorer_thumb_progress_seeding, completed, total, state.percent)
        state.phase == ExplorerThumbnailProgressPhase.PAUSED_FOR_TRANSFER ->
            stringResource(R.string.explorer_thumb_progress_paused, completed, total)
        else -> stringResource(R.string.explorer_thumb_progress_generating, completed, total, state.percent)
    }
    Column(modifier = modifier.fillMaxWidth().animateContentSize()) {
        LinearProgressIndicator(
            progress = { state.completedCount.toFloat() / state.totalEligibleCount.coerceAtLeast(1) },
            color = RootExplorerSkyBlue,
            trackColor = Color.Transparent,
            gapSize = 0.dp,
            drawStopIndicator = {},
            modifier = Modifier.fillMaxWidth().height(2.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = if (state.isActive) 48.dp else 24.dp)
                .semantics { contentDescription = statusText },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = statusText,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
            )
            if (state.isActive) {
                IconButton(onClick = onStop, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.explorer_thumb_progress_stop_cd),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
