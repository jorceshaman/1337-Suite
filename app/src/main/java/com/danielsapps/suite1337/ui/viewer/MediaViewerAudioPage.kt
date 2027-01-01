package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.danielsapps.suite1337.ui.components.SuiteSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.PlayerEnginePreference
import com.danielsapps.suite1337.ui.gallery.formatShortDuration
import kotlin.math.abs


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ViewerAudioPage(
    item: GalleryMediaItem,
    isActivePage: Boolean,
    playerState: HybridPlayerState,
    chromeVisible: Boolean,
    showManualDecoderSwitch: Boolean,
    onToggleChrome: () -> Unit,
    onSwipeUpInfo: () -> Unit,
    onSwipeDownDismiss: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSelectEngine: (PlayerEnginePreference) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    volumeBoostPercent: Int = 0,
    onOpenVolumeBooster: (() -> Unit)? = null
) {
    val activePos = if (isActivePage && playerState.uri == item.uri) playerState.positionMs else 0L
    val activeDur = if (isActivePage && playerState.uri == item.uri && playerState.durationMs > 0L) {
        playerState.durationMs
    } else {
        item.durationMs.coerceAtLeast(1L)
    }
    var dragAccum by remember { mutableStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101318))
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onToggleChrome() })
            }
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragAccum > 140f) onSwipeDownDismiss()
                        else if (dragAccum < -140f) onSwipeUpInfo()
                        dragAccum = 0f
                    },
                    onDragCancel = { dragAccum = 0f },
                    onVerticalDrag = { _, dragAmount -> dragAccum += dragAmount }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
                modifier = Modifier.size(112.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (item.extension.equals("m4b", ignoreCase = true)) {
                            Icons.Default.Headphones
                        } else {
                            Icons.Default.Audiotrack
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(56.dp)
                    )
                }
            }

            Text(
                text = item.displayName,
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color.White.copy(alpha = 0.12f)
            ) {
                Text(
                    text = if (isActivePage && playerState.uri == item.uri) {
                        stringResource(
                            R.string.player_queue_item_meta,
                            item.extension.uppercase(),
                            stringResource(playerState.activeEngine.labelRes)
                        )
                    } else {
                        item.extension.uppercase()
                    },
                    color = Color.White.copy(alpha = 0.9f),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            if (isActivePage && !playerState.fallbackReason.isNullOrBlank()) {
                Text(
                    text = playerState.fallbackReason,
                    color = Color(0xFF80D8FF),
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (isActivePage && !playerState.errorMessage.isNullOrBlank()) {
                Text(
                    text = playerState.errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            if (isActivePage && chromeVisible) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    SuiteSlider(
                        value = activePos.coerceIn(0L, activeDur).toFloat(),
                        onValueChange = { onSeekTo(it.toLong()) },
                        valueRange = 0f..activeDur.toFloat(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = formatShortDuration(activePos),
                            color = Color.White.copy(alpha = 0.8f),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = formatShortDuration(activeDur),
                            color = Color.White.copy(alpha = 0.8f),
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onSeekTo((activePos - 15_000L).coerceAtLeast(0L)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.player_skip_back_15s))
                    }
                    Button(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
                        Text(
                            stringResource(
                                if (playerState.isPlaying) R.string.player_action_pause else R.string.player_action_play
                            )
                        )
                    }
                    Button(
                        onClick = { onSeekTo((activePos + 30_000L).coerceAtMost(activeDur)) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.player_skip_forward_30s))
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (showManualDecoderSwitch) {
                        PlayerEnginePreference.entries.forEach { pref ->
                            FilterChip(
                                selected = playerState.preference == pref,
                                onClick = { onSelectEngine(pref) },
                                label = {
                                    Text(stringResource(pref.labelRes), style = MaterialTheme.typography.labelSmall)
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f).forEach { spd ->
                        FilterChip(
                            selected = abs(playerState.playbackSpeed - spd) < 0.05f,
                            onClick = { onSelectSpeed(spd) },
                            label = {
                                Text(
                                    stringResource(R.string.player_speed_chip, spd),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                    if (onOpenVolumeBooster != null) {
                        com.danielsapps.suite1337.ui.music.booster.VolumeBoosterQuickChip(
                            boostPercent = volumeBoostPercent,
                            onClick = onOpenVolumeBooster,
                            darkOverlay = true
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ViewerActionItem(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            color = tint,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium
        )
    }
}

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun decodeViewerHistogramSample(
    context: Context,
    uri: Uri,
    maxSidePx: Int
): Bitmap? {
    val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, optsBounds)
        }
    }
    if (optsBounds.outWidth > 0 && optsBounds.outHeight > 0) {
        var sampleSize = 1
        val maxDim = maxOf(optsBounds.outWidth, optsBounds.outHeight)
        while (maxDim / sampleSize > maxSidePx) {
            sampleSize *= 2
        }
        val decoded = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(
                    stream,
                    null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                )
            }
        }.getOrNull()
        if (decoded != null) return decoded
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val maxDim = maxOf(w, h)
                if (maxDim > maxSidePx) {
                    val scale = maxSidePx.toFloat() / maxDim.toFloat()
                    decoder.setTargetSize(
                        (w * scale).toInt().coerceAtLeast(1),
                        (h * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
    }
    return null
}
