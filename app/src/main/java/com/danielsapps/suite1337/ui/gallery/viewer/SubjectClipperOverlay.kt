package com.danielsapps.suite1337.ui.gallery.viewer

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R

/**
 * Full-screen subtle lifted-subject shimmer overlay and floating 5-action pill displayed when the
 * user long-presses a subject inside [com.danielsapps.suite1337.ui.viewer.MediaViewerScreen].
 */
@Composable
fun SubjectClipperOverlay(
    state: SubjectClipperState,
    onCopyClipboard: () -> Unit,
    onSavePng: () -> Unit,
    onOpenAsLayer: () -> Unit,
    onMakeSticker: () -> Unit,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    when (state) {
        SubjectClipperState.Idle -> Unit
        is SubjectClipperState.Segmenting -> {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.28f))
                    .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }, onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Surface(shape = RoundedCornerShape(20.dp), color = Color(0xDD18181C)) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, color = Color(0xFF80D8FF))
                        Text(stringResource(R.string.clipper_status_detecting), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        is SubjectClipperState.Lifted -> {
            val transition = rememberInfiniteTransition(label = "subject_shimmer")
            val shimmerOffset by transition.animateFloat(
                initialValue = -0.6f,
                targetValue = 1.6f,
                animationSpec = infiniteRepeatable(tween(durationMillis = 1900, easing = LinearEasing), RepeatMode.Restart),
                label = "shimmer_offset"
            )
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable(indication = null, interactionSource = remember { MutableInteractionSource() }, onClick = onDismiss)
            ) {
                val aspect = (state.cutoutBitmap.width.toFloat() / state.cutoutBitmap.height.coerceAtLeast(1)).coerceIn(0.4f, 2.2f)
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth(0.76f)
                        .aspectRatio(aspect)
                        .graphicsLayer { scaleX = 1.04f; scaleY = 1.04f }
                ) {
                    if (!state.cutoutBitmap.isRecycled) {
                        Image(
                            bitmap = state.cutoutBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.clipper_lifted_cd),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (!state.contourBitmap.isRecycled) {
                        val contourImg = remember(state.contourBitmap) { state.contourBitmap.asImageBitmap() }
                        Canvas(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.92f }) {
                            drawImage(contourImg, dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()))
                            val x0 = shimmerOffset * size.width
                            drawRect(
                                brush = Brush.linearGradient(
                                    colors = listOf(Color.Transparent, Color(0xFF80D8FF), Color.White, Color(0xFF80D8FF), Color.Transparent),
                                    start = Offset(x0 - size.width * 0.25f, 0f),
                                    end = Offset(x0 + size.width * 0.25f, size.height)
                                ),
                                blendMode = BlendMode.SrcAtop
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.clipper_model_badge_fmt, state.modelName),
                        color = Color.White.copy(alpha = 0.78f),
                        style = MaterialTheme.typography.labelSmall
                    )
                    Surface(
                        shape = RoundedCornerShape(28.dp),
                        color = Color(0xF21E1E24),
                        tonalElevation = 6.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ClipperPillButton(Icons.Default.ContentCopy, stringResource(R.string.clipper_action_copy), !state.isBusyAction, onCopyClipboard)
                            ClipperPillButton(Icons.Default.SaveAlt, stringResource(R.string.clipper_action_save_png), !state.isBusyAction, onSavePng)
                            ClipperPillButton(Icons.Default.Layers, stringResource(R.string.clipper_action_layer_studio), !state.isBusyAction, onOpenAsLayer)
                            ClipperPillButton(Icons.Default.AutoAwesome, stringResource(R.string.clipper_action_sticker), !state.isBusyAction, onMakeSticker)
                            ClipperPillButton(Icons.Default.Share, stringResource(R.string.viewer_primary_share), !state.isBusyAction, onShare)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClipperPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
