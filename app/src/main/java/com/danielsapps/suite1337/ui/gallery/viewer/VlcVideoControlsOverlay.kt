package com.danielsapps.suite1337.ui.gallery.viewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Snooze
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.player.HybridPlayerState
import com.danielsapps.suite1337.core.player.MediaChapter
import com.danielsapps.suite1337.core.player.VideoScaleMode
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.gallery.formatShortDuration
import com.danielsapps.suite1337.ui.viewer.AbLoopState
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

enum class VideoOrientationLockMode(@get:androidx.annotation.StringRes val labelRes: Int) {
    AUTO(R.string.viewer_orientation_auto),
    LANDSCAPE(R.string.viewer_orientation_landscape),
    PORTRAIT(R.string.viewer_orientation_portrait);

    fun nextMode(): VideoOrientationLockMode {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }
}

sealed interface VlcGestureHudState {
    data class Brightness(val windowBrightness: Float) : VlcGestureHudState
    data class Volume(val totalPercent: Float, val boostPercent: Int) : VlcGestureHudState
    data class SeekPreview(val deltaMs: Long, val targetMs: Long, val durationMs: Long) : VlcGestureHudState
    data class DoubleTapSeek(val isForward: Boolean) : VlcGestureHudState
    data class ToastMessage(val label: String) : VlcGestureHudState
}

private val AmberBoostColor = Color(0xFFFFB300)

/**
 * Full-screen touch absorber blocking accidental video gestures while controls are locked,
 * revealing a floating `Unlock` pill briefly on tap.
 */
@Composable
fun VlcControlsLockedOverlay(
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showUnlockPill by remember { mutableStateOf(true) }
    LaunchedEffect(showUnlockPill) {
        if (showUnlockPill) {
            delay(3_000L)
            showUnlockPill = false
        }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { showUnlockPill = !showUnlockPill }
    ) {
        AnimatedVisibility(
            visible = showUnlockPill,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .statusBarsPadding()
                .padding(16.dp)
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.82f),
                shape = RoundedCornerShape(24.dp),
                onClick = onUnlock,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.LockOpen, contentDescription = null, tint = AmberBoostColor, modifier = Modifier.size(20.dp))
                    Text(
                        text = stringResource(R.string.viewer_controls_unlock_pill),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
fun VlcGestureFeedbackHud(
    hudState: VlcGestureHudState?,
    isHoldSpeed2x: Boolean,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // Top-center hold-press 2.0x speed badge
        AnimatedVisibility(
            visible = isHoldSpeed2x,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 68.dp)
        ) {
            Surface(color = Color.Black.copy(alpha = 0.82f), shape = RoundedCornerShape(24.dp)) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.FastForward, contentDescription = null, tint = AmberBoostColor, modifier = Modifier.size(18.dp))
                    Text(
                        text = stringResource(R.string.viewer_hud_hold_speed),
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        // Center transient Brightness / Volume (0-200% w/ amber boost) / Seek / Toast HUD
        AnimatedVisibility(
            visible = hudState != null,
            enter = fadeIn(tween(100)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val current = hudState ?: return@AnimatedVisibility
            Surface(color = Color.Black.copy(alpha = 0.82f), shape = RoundedCornerShape(16.dp)) {
                when (current) {
                    is VlcGestureHudState.Brightness -> {
                        val isAuto = OpenedMediaBrightnessPolicy.isAutoBrightness(current.windowBrightness)
                        val pct = if (isAuto) 0f else current.windowBrightness.coerceIn(0f, 1f)
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Rounded.BrightnessHigh, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
                            Text(
                                text = if (isAuto) stringResource(R.string.viewer_hud_brightness_auto)
                                else stringResource(R.string.viewer_hud_brightness, (pct * 100f).roundToInt()),
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Canvas(modifier = Modifier.size(width = 140.dp, height = 8.dp)) {
                                    drawRoundRect(Color.White.copy(alpha = 0.25f), cornerRadius = CornerRadius(4f, 4f))
                                    if (!isAuto) {
                                        drawRoundRect(
                                            Color.White,
                                            size = Size(size.width * pct, size.height),
                                            cornerRadius = CornerRadius(4f, 4f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is VlcGestureHudState.Volume -> {
                        val isBoosted = current.boostPercent > 0
                        val rounded = current.totalPercent.roundToInt().coerceIn(0, 200)
                        val normFraction = (current.totalPercent / 200f).coerceIn(0f, 1f)
                        Column(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (rounded == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = null,
                                tint = if (isBoosted) AmberBoostColor else Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = if (isBoosted) {
                                    stringResource(R.string.viewer_hud_volume_boost, rounded, current.boostPercent)
                                } else {
                                    stringResource(R.string.viewer_hud_volume, rounded)
                                },
                                color = if (isBoosted) AmberBoostColor else Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Canvas(modifier = Modifier.size(width = 160.dp, height = 10.dp)) {
                                    val midX = size.width * 0.5f
                                    drawRoundRect(Color.White.copy(alpha = 0.25f), cornerRadius = CornerRadius(5f, 5f))
                                    val baseFill = (normFraction.coerceAtMost(0.5f) / 0.5f) * midX
                                    if (baseFill > 0f) {
                                        drawRoundRect(
                                            Color.White,
                                            size = Size(baseFill, size.height),
                                            cornerRadius = CornerRadius(5f, 5f)
                                        )
                                    }
                                    if (normFraction > 0.5f) {
                                        val boostFill = ((normFraction - 0.5f) / 0.5f) * midX
                                        drawRoundRect(
                                            AmberBoostColor,
                                            topLeft = Offset(midX, 0f),
                                            size = Size(boostFill, size.height),
                                            cornerRadius = CornerRadius(5f, 5f)
                                        )
                                    }
                                    // Visible 100% tick mark at midpoint
                                    drawRect(
                                        color = Color.Black.copy(alpha = 0.9f),
                                        topLeft = Offset(midX - 1.5f, -2f),
                                        size = Size(3f, size.height + 4f)
                                    )
                                }
                            }
                        }
                    }
                    is VlcGestureHudState.SeekPreview -> {
                        val sign = if (current.deltaMs >= 0L) "+" else "-"
                        val deltaStr = "$sign${formatShortDuration(abs(current.deltaMs))}"
                        Text(
                            text = stringResource(
                                R.string.viewer_hud_seek_preview,
                                deltaStr,
                                formatShortDuration(current.targetMs),
                                formatShortDuration(current.durationMs)
                            ),
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                        )
                    }
                    is VlcGestureHudState.DoubleTapSeek -> {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                if (current.isForward) Icons.Rounded.Forward10 else Icons.Rounded.Replay10,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = stringResource(
                                    if (current.isForward) R.string.viewer_hud_double_tap_forward
                                    else R.string.viewer_hud_double_tap_back
                                ),
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    is VlcGestureHudState.ToastMessage -> {
                        Text(
                            text = current.label,
                            color = Color.White,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun VlcVideoControlsOverlay(
    visible: Boolean,
    playerState: HybridPlayerState,
    videoScaleMode: VideoScaleMode,
    chapters: List<MediaChapter>,
    abLoop: AbLoopState,
    isScrubbing: Boolean,
    scrubMs: Float,
    canNavigateSiblings: Boolean,
    liveLevelerMode: LiveLevelerMode,
    showLevelerControl: Boolean,
    showPipControl: Boolean,
    showBackgroundAudioControl: Boolean,
    showShareControl: Boolean,
    orientationLockMode: VideoOrientationLockMode,
    sleepTimerRemainingSec: Int?,
    sleepAtEndOfVideo: Boolean,
    horizontalDragSeekEnabled: Boolean,
    onControlsTopYChanged: (Float) -> Unit,
    onUserInteraction: () -> Unit,
    onScrubChange: (Float) -> Unit,
    onScrubFinished: (Long) -> Unit,
    onLockControls: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekDeltaMs: (Long) -> Unit,
    onPrevItem: (() -> Unit)?,
    onNextItem: (() -> Unit)?,
    onCycleLevelerMode: () -> Unit,
    onOpenTracksAndSync: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onCycleAspectRatio: () -> Unit,
    onToggleMute: () -> Unit,
    onOpenAbLoopControls: () -> Unit,
    onRequestPip: (() -> Unit)?,
    onPlayAsAudio: (() -> Unit)?,
    onCycleOrientationLock: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onToggleDragSeekMode: () -> Unit,
    onEditVideo: () -> Unit,
    onShareVideo: (() -> Unit)?,
    onDeleteVideo: () -> Unit,
    onMoreActions: () -> Unit,
    onTryRepair: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    var showRemainingTime by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        // Center Transport Cluster
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (canNavigateSiblings && onPrevItem != null) {
                    IconButton(
                        onClick = { onPrevItem(); onUserInteraction() },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    ) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = stringResource(R.string.viewer_prev_item_cd), tint = Color.White)
                    }
                }
                IconButton(
                    onClick = { onSeekDeltaMs(-10_000L); onUserInteraction() },
                    modifier = Modifier
                        .size(52.dp)
                        .background(Color.Black.copy(alpha = 0.58f), CircleShape)
                ) {
                    Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.viewer_rewind_10s_cd), tint = Color.White, modifier = Modifier.size(30.dp))
                }
                IconButton(
                    onClick = { onTogglePlayPause(); onUserInteraction() },
                    modifier = Modifier
                        .size(68.dp)
                        .background(Color.Black.copy(alpha = 0.72f), CircleShape)
                ) {
                    Icon(
                        imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(if (playerState.isPlaying) R.string.player_action_pause else R.string.player_action_play),
                        tint = Color.White,
                        modifier = Modifier.size(42.dp)
                    )
                }
                IconButton(
                    onClick = { onSeekDeltaMs(10_000L); onUserInteraction() },
                    modifier = Modifier
                        .size(52.dp)
                        .background(Color.Black.copy(alpha = 0.58f), CircleShape)
                ) {
                    Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.viewer_forward_10s_cd), tint = Color.White, modifier = Modifier.size(30.dp))
                }
                if (canNavigateSiblings && onNextItem != null) {
                    IconButton(
                        onClick = { onNextItem(); onUserInteraction() },
                        modifier = Modifier
                            .size(48.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    ) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = stringResource(R.string.viewer_next_item_cd), tint = Color.White)
                    }
                }
            }
        }

        // Bottom VLC HUD & Quick-Tools Strip
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onGloballyPositioned { coords -> onControlsTopYChanged(coords.positionInParent().y) }
        ) {
            val duration = playerState.durationMs.coerceAtLeast(1L)
            val currentPos = if (isScrubbing) scrubMs.toLong() else playerState.positionMs.coerceIn(0L, duration)
            val activeChapter = remember(chapters, currentPos) {
                chapters.lastOrNull { currentPos >= it.startMs }
            }

            Surface(
                color = Color.Black.copy(alpha = 0.80f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    playerState.errorMessage?.let { err ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(err, color = Color(0xFFFF8A80), style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                            if (onTryRepair != null) {
                                TextButton(onClick = onTryRepair) {
                                    Text(stringResource(R.string.viewer_try_repair), color = Color(0xFFFFD54F))
                                }
                            }
                        }
                    }

                    if (activeChapter != null) {
                        Text(
                            text = stringResource(R.string.viewer_chapter_prefix, activeChapter.title),
                            color = Color(0xFF80D8FF),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }

                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = formatShortDuration(currentPos),
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                SuiteSlider(
                                    value = currentPos.toFloat().coerceIn(0f, duration.toFloat()),
                                    onValueChange = { onScrubChange(it); onUserInteraction() },
                                    onValueChangeFinished = { onScrubFinished(scrubMs.toLong()) },
                                    valueRange = 0f..duration.toFloat(),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (chapters.isNotEmpty() && duration > 1L) {
                                    Canvas(modifier = Modifier.fillMaxWidth().height(12.dp).padding(horizontal = 10.dp)) {
                                        chapters.forEach { ch ->
                                            val frac = (ch.startMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                                            val x = frac * size.width
                                            drawLine(
                                                color = Color(0xFFFFD54F),
                                                start = Offset(x, 0f),
                                                end = Offset(x, size.height),
                                                strokeWidth = 3f
                                            )
                                        }
                                    }
                                }
                            }
                            val rightText = if (showRemainingTime && playerState.durationMs > 0L) {
                                stringResource(
                                    R.string.viewer_remaining_time_prefix,
                                    formatShortDuration((playerState.durationMs - currentPos).coerceAtLeast(0L))
                                )
                            } else {
                                formatShortDuration(playerState.durationMs)
                            }
                            Text(
                                text = rightText,
                                color = Color.White,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier
                                    .clickable { showRemainingTime = !showRemainingTime; onUserInteraction() }
                                    .padding(horizontal = 4.dp, vertical = 6.dp)
                            )
                        }
                    }

                    // Row 1: Primary VLC Controls (Lock, Live Leveler, Tracks & Sync, Speed, Aspect Ratio)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VlcToolChip(
                            icon = Icons.Rounded.Lock,
                            label = stringResource(R.string.viewer_controls_lock_btn),
                            selected = false,
                            onClick = { onLockControls() }
                        )
                        if (showLevelerControl) {
                            val isActive = liveLevelerMode != LiveLevelerMode.OFF
                            VlcToolChip(
                                icon = Icons.Rounded.GraphicEq,
                                label = if (isActive) {
                                    stringResource(R.string.leveler_chip_label, stringResource(liveLevelerMode.shortLabelRes))
                                } else {
                                    stringResource(R.string.leveler_chip_off)
                                },
                                selected = isActive,
                                onClick = { onCycleLevelerMode(); onUserInteraction() }
                            )
                        }
                        val hasSubs = playerState.subtitleTracks.any { it.isSelected }
                        val hasDelay = playerState.audioDelayMs != 0L || playerState.subtitleDelayMs != 0L
                        VlcToolChip(
                            icon = Icons.Rounded.Audiotrack,
                            label = stringResource(R.string.viewer_quick_tracks_sync),
                            selected = hasSubs || hasDelay,
                            onClick = { onOpenTracksAndSync(); onUserInteraction() }
                        )
                        Box {
                            VlcToolChip(
                                icon = Icons.Rounded.FastForward,
                                label = stringResource(R.string.player_speed_chip, playerState.playbackSpeed),
                                selected = abs(playerState.playbackSpeed - 1.0f) >= 0.05f,
                                onClick = { showSpeedMenu = true; onUserInteraction() }
                            )
                            DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { showSpeedMenu = false }) {
                                listOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f, 4.0f).forEach { spd ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.player_speed_chip, spd)) },
                                        onClick = {
                                            showSpeedMenu = false
                                            onSelectSpeed(spd)
                                            onUserInteraction()
                                        }
                                    )
                                }
                            }
                        }
                        VlcToolChip(
                            icon = Icons.Rounded.AspectRatio,
                            label = stringResource(videoScaleMode.labelRes),
                            selected = videoScaleMode != VideoScaleMode.FIT && videoScaleMode != VideoScaleMode.BEST_FIT,
                            onClick = { onCycleAspectRatio(); onUserInteraction() }
                        )
                    }

                    // Row 2: Secondary Quick-Tools & Viewer Actions
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VlcToolChip(
                            icon = if (playerState.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            label = stringResource(if (playerState.isMuted) R.string.viewer_action_unmute else R.string.viewer_action_mute),
                            selected = playerState.isMuted,
                            onClick = { onToggleMute(); onUserInteraction() }
                        )
                        VlcToolChip(
                            icon = Icons.Rounded.Loop,
                            label = if (abLoop.isEnabled && abLoop.startMs != null && abLoop.endMs != null) {
                                stringResource(R.string.viewer_ab_range, formatShortDuration(abLoop.startMs), formatShortDuration(abLoop.endMs))
                            } else stringResource(R.string.viewer_quick_ab),
                            selected = abLoop.isEnabled || abLoop.startMs != null,
                            onClick = { onOpenAbLoopControls(); onUserInteraction() }
                        )
                        if (showPipControl && onRequestPip != null) {
                            VlcToolChip(
                                icon = Icons.Rounded.PictureInPictureAlt,
                                label = stringResource(R.string.viewer_quick_pip),
                                selected = false,
                                onClick = { onRequestPip(); onUserInteraction() }
                            )
                        }
                        if (showBackgroundAudioControl && onPlayAsAudio != null) {
                            VlcToolChip(
                                icon = Icons.Rounded.Headphones,
                                label = stringResource(R.string.viewer_quick_audio),
                                selected = false,
                                onClick = { onPlayAsAudio(); onUserInteraction() }
                            )
                        }
                        VlcToolChip(
                            icon = Icons.Rounded.ScreenRotation,
                            label = stringResource(orientationLockMode.labelRes),
                            selected = orientationLockMode != VideoOrientationLockMode.AUTO,
                            onClick = { onCycleOrientationLock(); onUserInteraction() }
                        )
                        val sleepActive = sleepAtEndOfVideo || (sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0)
                        val sleepLabel = when {
                            sleepAtEndOfVideo -> stringResource(R.string.viewer_sleep_timer_end_video)
                            sleepTimerRemainingSec != null && sleepTimerRemainingSec > 0 ->
                                stringResource(R.string.viewer_sleep_timer_badge, ((sleepTimerRemainingSec + 59) / 60).coerceAtLeast(1))
                            else -> stringResource(R.string.viewer_quick_sleep)
                        }
                        VlcToolChip(
                            icon = Icons.Rounded.Snooze,
                            label = sleepLabel,
                            selected = sleepActive,
                            onClick = { onOpenSleepTimer(); onUserInteraction() }
                        )
                        VlcToolChip(
                            icon = Icons.Rounded.Swipe,
                            label = stringResource(
                                if (horizontalDragSeekEnabled) R.string.viewer_quick_drag_seek
                                else R.string.viewer_quick_swipe_nav
                            ),
                            selected = horizontalDragSeekEnabled,
                            onClick = { onToggleDragSeekMode(); onUserInteraction() }
                        )
                        VlcToolChip(
                            icon = Icons.Rounded.Tune,
                            label = stringResource(R.string.viewer_primary_edit),
                            selected = false,
                            onClick = { onEditVideo(); onUserInteraction() }
                        )
                        if (showShareControl && onShareVideo != null) {
                            VlcToolChip(
                                icon = Icons.Rounded.Share,
                                label = stringResource(R.string.viewer_primary_share),
                                selected = false,
                                onClick = { onShareVideo(); onUserInteraction() }
                            )
                        }
                        VlcToolChip(
                            icon = Icons.Rounded.DeleteOutline,
                            label = stringResource(R.string.viewer_primary_delete),
                            selected = false,
                            tint = Color(0xFFFF8A80),
                            onClick = { onDeleteVideo(); onUserInteraction() }
                        )
                        VlcToolChip(
                            icon = Icons.Rounded.MoreHoriz,
                            label = stringResource(R.string.viewer_primary_more),
                            selected = false,
                            onClick = { onMoreActions(); onUserInteraction() }
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

@Composable
private fun VlcToolChip(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        colors = FilterChipDefaults.filterChipColors(
            labelColor = tint,
            iconColor = tint,
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
        ),
        modifier = Modifier.heightIn(min = 48.dp)
    )
}
