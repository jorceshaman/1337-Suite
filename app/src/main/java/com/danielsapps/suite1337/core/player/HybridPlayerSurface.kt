package com.danielsapps.suite1337.core.player

import android.view.Gravity
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.SubtitleView
import com.danielsapps.suite1337.R
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private data class HybridSurfaceRenderState(
    val activeEngine: ActivePlayerEngine,
    val isBuffering: Boolean,
    val didAutoFallback: Boolean,
    val videoScaleMode: VideoScaleMode,
    val videoWidth: Int,
    val videoHeight: Int
)

private fun HybridPlayerState.toSurfaceRenderState(): HybridSurfaceRenderState =
    HybridSurfaceRenderState(
        activeEngine = activeEngine,
        isBuffering = isBuffering,
        didAutoFallback = didAutoFallback,
        videoScaleMode = videoScaleMode,
        videoWidth = videoWidth,
        videoHeight = videoHeight
    )

private fun snapshotSurfaceRenderState(player: HybridMediaPlayer): HybridSurfaceRenderState =
    player.state.value.toSurfaceRenderState()

/**
 * Container that sizes its child [TextureView] cleanly to `FIT` or `ZOOM_TO_FILL` based on the
 * stream's aspect ratio so Compose `graphicsLayer` pinch-zoom, double-tap zoom, pan, and
 * swipe-down dismiss operate smoothly on live/paused video frames without `SurfaceView`
 * overlay punch-through glitches.
 */
@OptIn(UnstableApi::class)
private class AspectRatioTextureContainer(
    context: android.content.Context
) : FrameLayout(context) {
    val textureView = TextureView(context)
    val subtitleView = SubtitleView(context)

    var videoWidth: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var videoHeight: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    var scaleMode: VideoScaleMode = VideoScaleMode.FIT
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    init {
        clipChildren = true
        clipToPadding = true
        isClickable = false
        isLongClickable = false
        isFocusable = false
        textureView.isClickable = false
        textureView.isLongClickable = false
        textureView.isFocusable = false
        subtitleView.isClickable = false
        subtitleView.isLongClickable = false
        subtitleView.isFocusable = false
        addView(
            textureView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
        addView(
            subtitleView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
        )
    }

    // Never let TextureView or SubtitleView swallow single/double taps intended for Compose gestures.
    override fun onInterceptTouchEvent(ev: android.view.MotionEvent?): Boolean = false

    override fun onTouchEvent(event: android.view.MotionEvent?): Boolean = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val containerW = measuredWidth
        val containerH = measuredHeight
        if (containerW <= 0 || containerH <= 0 || videoWidth <= 0 || videoHeight <= 0) {
            return
        }
        val targetW: Int
        val targetH: Int
        when (scaleMode) {
            VideoScaleMode.STRETCH -> {
                targetW = containerW
                targetH = containerH
            }
            VideoScaleMode.RATIO_16_9,
            VideoScaleMode.RATIO_4_3,
            VideoScaleMode.ORIGINAL_1_1 -> {
                val forcedRatio = when (scaleMode) {
                    VideoScaleMode.RATIO_16_9 -> 16f / 9f
                    VideoScaleMode.RATIO_4_3 -> 4f / 3f
                    else -> 1f
                }
                val viewRatio = containerW.toFloat() / containerH.toFloat()
                if (forcedRatio > viewRatio) {
                    targetW = containerW
                    targetH = (containerW / forcedRatio).toInt().coerceAtLeast(1)
                } else {
                    targetH = containerH
                    targetW = (containerH * forcedRatio).toInt().coerceAtLeast(1)
                }
            }
            VideoScaleMode.BEST_FIT,
            VideoScaleMode.FIT,
            VideoScaleMode.ZOOM_TO_FILL -> {
                val videoRatio = videoWidth.toFloat() / videoHeight.toFloat()
                val viewRatio = containerW.toFloat() / containerH.toFloat()
                val useWidth = if (scaleMode == VideoScaleMode.ZOOM_TO_FILL) {
                    videoRatio < viewRatio
                } else {
                    videoRatio > viewRatio
                }
                if (useWidth) {
                    targetW = containerW
                    targetH = (containerW / videoRatio).toInt().coerceAtLeast(1)
                } else {
                    targetH = containerH
                    targetW = (containerH * videoRatio).toInt().coerceAtLeast(1)
                }
            }
        }
        textureView.measure(
            MeasureSpec.makeMeasureSpec(targetW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(targetH, MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val parentW = right - left
        val parentH = bottom - top
        val texW = textureView.measuredWidth.takeIf { it > 0 } ?: parentW
        val texH = textureView.measuredHeight.takeIf { it > 0 } ?: parentH
        val tx = (parentW - texW) / 2
        val ty = (parentH - texH) / 2
        textureView.layout(tx, ty, tx + texW, ty + texH)
        subtitleView.layout(0, 0, parentW, parentH)
    }
}

@OptIn(UnstableApi::class)
@Composable
fun HybridPlayerSurface(
    player: HybridMediaPlayer,
    modifier: Modifier = Modifier,
    showEngineBadge: Boolean = true,
    videoScaleMode: VideoScaleMode? = null,
    onSurfaceContainerAvailable: ((android.view.View?) -> Unit)? = null
) {
    val stateFlow = remember(player) {
        player.state
            .map { it.toSurfaceRenderState() }
            .distinctUntilChanged()
    }
    val initialState = remember(player) { snapshotSurfaceRenderState(player) }
    val state by stateFlow.collectAsStateWithLifecycle(initialValue = initialState)
    val effectiveScaleMode = videoScaleMode ?: state.videoScaleMode

    Box(
        modifier = modifier
            .clipToBounds()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        when (state.activeEngine) {
            ActivePlayerEngine.EXO_PLAYER -> {
                key(player) {
                    var boundContainer by remember { mutableStateOf<AspectRatioTextureContainer?>(null) }
                    DisposableEffect(player) {
                        onDispose {
                            boundContainer?.let { player.detachExoTextureView(it.textureView) }
                            boundContainer = null
                        }
                    }
                    AndroidView(
                        factory = { ctx ->
                            AspectRatioTextureContainer(ctx).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                videoWidth = state.videoWidth
                                videoHeight = state.videoHeight
                                scaleMode = effectiveScaleMode
                                boundContainer = this
                                player.attachExoTextureView(textureView, subtitleView)
                                player.setVideoScaleMode(effectiveScaleMode)
                                onSurfaceContainerAvailable?.invoke(textureView)
                            }
                        },
                        update = { container ->
                            container.videoWidth = state.videoWidth
                            container.videoHeight = state.videoHeight
                            container.scaleMode = effectiveScaleMode
                            boundContainer = container
                            player.attachExoTextureView(container.textureView, container.subtitleView)
                            player.setVideoScaleMode(effectiveScaleMode)
                            onSurfaceContainerAvailable?.invoke(container.textureView)
                        },
                        onRelease = { container ->
                            onSurfaceContainerAvailable?.invoke(null)
                            player.detachExoTextureView(container.textureView)
                            if (boundContainer === container) boundContainer = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            ActivePlayerEngine.LIB_VLC -> {
                key(player) {
                    var boundContainer by remember { mutableStateOf<AspectRatioTextureContainer?>(null) }
                    DisposableEffect(player) {
                        onDispose {
                            boundContainer?.let { player.detachVlcTextureView(it.textureView) }
                            boundContainer = null
                        }
                    }
                    AndroidView(
                        factory = { ctx ->
                            AspectRatioTextureContainer(ctx).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                videoWidth = state.videoWidth
                                videoHeight = state.videoHeight
                                scaleMode = effectiveScaleMode
                                subtitleView.visibility = android.view.View.GONE
                                boundContainer = this
                                player.attachVlcTextureView(textureView)
                                player.setVideoScaleMode(effectiveScaleMode)
                                onSurfaceContainerAvailable?.invoke(textureView)
                            }
                        },
                        update = { container ->
                            container.videoWidth = state.videoWidth
                            container.videoHeight = state.videoHeight
                            container.scaleMode = effectiveScaleMode
                            boundContainer = container
                            player.attachVlcTextureView(container.textureView)
                            player.setVideoScaleMode(effectiveScaleMode)
                            onSurfaceContainerAvailable?.invoke(container.textureView)
                        },
                        onRelease = { container ->
                            onSurfaceContainerAvailable?.invoke(null)
                            player.detachVlcTextureView(container.textureView)
                            if (boundContainer === container) boundContainer = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            ActivePlayerEngine.ANDROID_MIDI -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(56.dp)
                    )
                    Text(
                        text = stringResource(R.string.player_midi_synth_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
            }
        }

        if (state.isBuffering) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (showEngineBadge) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
            ) {
                val engineLabel = stringResource(state.activeEngine.labelRes)
                Text(
                    text = if (state.didAutoFallback) {
                        stringResource(R.string.player_engine_auto_badge, engineLabel)
                    } else {
                        engineLabel
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}
