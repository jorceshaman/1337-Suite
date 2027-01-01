package com.danielsapps.suite1337.ui.camera.photoscan

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanDotGuideController
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanGuideStage
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionState
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Compact 1-tap Glare Removal speed toggle (`On` [4-Dot Multi-Angle] vs. `Off` [Instant 1-Shot
 * Matte Scan]) surfaced in the top bar of both `ProCameraScreen` and `DocumentScannerScreen`.
 */
@Composable
fun PhotoScanGlareToggleChip(
    enabled: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cd = stringResource(R.string.photoscan_glare_toggle_cd)
    FilterChip(
        selected = enabled,
        onClick = onToggle,
        leadingIcon = {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        },
        label = {
            Text(
                text = stringResource(
                    if (enabled) R.string.photoscan_glare_toggle_on
                    else R.string.photoscan_glare_toggle_off
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.Black.copy(alpha = 0.62f),
            labelColor = Color.White,
            iconColor = Color.White.copy(alpha = 0.8f),
            selectedContainerColor = Color(0xFFFFD54F),
            selectedLabelColor = Color.Black,
            selectedLeadingIconColor = Color.Black
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = cd }
    )
}

/**
 * Guided `1 + 4`-dot multi-angle PhotoScan viewfinder overlay shared by `ProCameraScreen` and
 * `LiveAutoscanCameraPane`. Draws the locked quad, 4 live target dots (`✓` when captured),
 * center alignment ring with ~300 ms dwell arc, directional pan arrow, **Keep Phone Level** tilt
 * guard banner, and fusion progress card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoScanCaptureOverlay(
    state: PhotoScanSessionState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    topBannerPaddingDp: Int = 112
) {
    val guide = state.guideUpdate
    val isTrackingDots = guide.stage != PhotoScanGuideStage.IDLE &&
        guide.stage != PhotoScanGuideStage.COMPLETE &&
        guide.glareRemovalEnabled &&
        !state.isFusing

    Box(modifier = modifier.fillMaxSize()) {
        if (isTrackingDots) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Locked base print quad outline
                guide.baseQuad?.let { quad ->
                    val pts = quad.asList().map { Offset(it.x * w, it.y * h) }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        lineTo(pts[1].x, pts[1].y)
                        lineTo(pts[2].x, pts[2].y)
                        lineTo(pts[3].x, pts[3].y)
                        close()
                    }
                    drawPath(path, color = Color(0xFF29B6F6).copy(alpha = 0.12f))
                    drawPath(path, color = Color(0xFF29B6F6).copy(alpha = 0.85f), style = Stroke(width = 2.5.dp.toPx()))
                }

                // 4 quadrant target dots
                val dotRadius = 20.dp.toPx()
                guide.dots.forEach { dot ->
                    val cx = dot.liveX * w
                    val cy = dot.liveY * h
                    val center = Offset(cx, cy)
                    val isActive = dot.index == guide.activeDotIndex
                    when {
                        dot.captured -> {
                            drawCircle(Color(0xFF00E676), radius = dotRadius, center = center)
                            // Crisp vector checkmark
                            val r = dotRadius * 0.48f
                            val p = Path().apply {
                                moveTo(cx - r, cy + r * 0.05f)
                                lineTo(cx - r * 0.25f, cy + r * 0.72f)
                                lineTo(cx + r, cy - r * 0.65f)
                            }
                            drawPath(
                                p,
                                color = Color.Black,
                                style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                        isActive -> {
                            drawCircle(Color.White.copy(alpha = 0.22f), radius = dotRadius * 1.15f, center = center)
                            drawCircle(Color(0xFFFFD54F), radius = dotRadius, center = center, style = Stroke(width = 3.5.dp.toPx()))
                            drawCircle(Color(0xFFFFD54F), radius = 6.dp.toPx(), center = center)
                        }
                        else -> {
                            drawCircle(Color.White.copy(alpha = 0.72f), radius = dotRadius * 0.85f, center = center, style = Stroke(width = 2.5.dp.toPx()))
                            drawCircle(Color.White.copy(alpha = 0.72f), radius = 4.dp.toPx(), center = center)
                        }
                    }
                }

                // Center alignment ring + dwell progress arc
                val center = Offset(w * 0.5f, h * 0.5f)
                val ringR = 34.dp.toPx()
                val ringColor = when {
                    guide.isTiltExcessive || guide.isJittering -> Color(0xFFFFB300)
                    guide.dwellProgress > 0f -> Color(0xFF00E676)
                    else -> Color.White
                }
                drawCircle(ringColor.copy(alpha = 0.90f), radius = ringR, center = center, style = Stroke(width = 3.dp.toPx()))
                if (guide.dwellProgress > 0f) {
                    drawArc(
                        color = Color(0xFF00E676),
                        startAngle = -90f,
                        sweepAngle = guide.dwellProgress * 360f,
                        useCenter = false,
                        topLeft = Offset(center.x - ringR - 5.dp.toPx(), center.y - ringR - 5.dp.toPx()),
                        size = Size((ringR + 5.dp.toPx()) * 2f, (ringR + 5.dp.toPx()) * 2f),
                        style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                    )
                }

                // Directional pan arrow pointing toward the nearest uncaptured dot
                val arrowMag = hypot(guide.arrowDx, guide.arrowDy)
                if (arrowMag > 0.045f) {
                    val angle = atan2(guide.arrowDy, guide.arrowDx)
                    val startDist = ringR + 10.dp.toPx()
                    val endDist = startDist + (arrowMag * size.minDimension * 0.35f).coerceIn(22.dp.toPx(), 64.dp.toPx())
                    val tip = Offset(center.x + cos(angle) * endDist, center.y + sin(angle) * endDist)
                    val tail = Offset(center.x + cos(angle) * startDist, center.y + sin(angle) * startDist)
                    drawLine(ringColor, tail, tip, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                    val headLen = 12.dp.toPx()
                    val leftWing = Offset(
                        tip.x - cos(angle - 0.55f) * headLen,
                        tip.y - sin(angle - 0.55f) * headLen
                    )
                    val rightWing = Offset(
                        tip.x - cos(angle + 0.55f) * headLen,
                        tip.y - sin(angle + 0.55f) * headLen
                    )
                    drawLine(ringColor, tip, leftWing, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(ringColor, tip, rightWing, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }

        // Top step / warning banner
        Surface(
            color = Color.Black.copy(alpha = 0.74f),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = topBannerPaddingDp.dp, start = 16.dp, end = 16.dp)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                when {
                    state.isFusing -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                color = Color(0xFF00E676),
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.photoscan_fusing_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (state.fusionPercent / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(R.string.photoscan_fusing_progress_fmt, state.fusionPercent),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    guide.stage == PhotoScanGuideStage.IDLE -> {
                        Text(
                            text = stringResource(R.string.photoscan_step0_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFFFFD54F),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(
                                if (guide.glareRemovalEnabled) R.string.photoscan_step0_hint_multi
                                else R.string.photoscan_step0_hint_fast
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    isTrackingDots -> {
                        Text(
                            text = pluralStringResource(
                                R.plurals.photoscan_dots_progress,
                                guide.completedDotCount,
                                guide.completedDotCount,
                                PhotoScanDotGuideController.DOT_COUNT
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            color = Color(0xFF00E676),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.photoscan_dot_guide_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (guide.isTiltExcessive) {
                                StatusBadgeChip(
                                    text = stringResource(
                                        R.string.photoscan_warn_keep_level,
                                        String.format(Locale.US, "%.0f", guide.tiltDeltaDeg)
                                    )
                                )
                            } else if (guide.isJittering) {
                                StatusBadgeChip(text = stringResource(R.string.photoscan_warn_hold_steady))
                            } else if (guide.isBlurry) {
                                StatusBadgeChip(text = stringResource(R.string.photoscan_warn_focusing))
                            }
                        }
                        TextButton(
                            onClick = onCancel,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.photoscan_cancel_btn), color = Color.White)
                        }
                    }
                }
            }
        }
    }
}
